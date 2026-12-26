import java.io.File
import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

val keystorePropsFile = rootProject.file("release.properties")
val keystoreProps = Properties()

val hasValidSigningProps = if (keystorePropsFile.exists()) {
    FileInputStream(keystorePropsFile).use { keystoreProps.load(it) }
    listOf("storeFile", "storePassword", "keyAlias", "keyPassword").all { key ->
        !keystoreProps.getProperty(key).isNullOrBlank()
    }
} else {
    false
}

// ========== 字体子集化配置 ==========
val fontSourceDir = listOf(
    project.file("font-source"),
    rootProject.file("font-source")
).firstOrNull { it.exists() } ?: project.file("font-source")

val generatedFontResDir = layout.buildDirectory.dir("generated/font-res")
val fontCharsFile = layout.buildDirectory.file("generated/font-chars.txt")

fun runCmd(cmd: List<String>, workDir: File) {
    val pb = ProcessBuilder(cmd)
    pb.directory(workDir)
    pb.redirectErrorStream(true)
    val proc = pb.start()
    val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    val code = proc.waitFor()
    if (out.isNotBlank()) println(out.trim())
    if (code != 0) {
        throw GradleException("Command failed ($code): ${cmd.joinToString(" ")}")
    }
}

val collectCharsPython = """
import os, argparse
parser = argparse.ArgumentParser()
parser.add_argument("--root", default=".")
parser.add_argument("--out", required=True)
args = parser.parse_args()

EXTS = {".xml", ".java", ".kt", ".kts", ".gradle", ".properties",
        ".json", ".html", ".js", ".txt", ".md"}
SKIP_DIRS = {"build", ".git", ".gradle", ".idea", "node_modules", ".cxx", "generated"}

chars = set()
for dirpath, dirnames, filenames in os.walk(args.root):
    dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
    for fn in filenames:
        if os.path.splitext(fn)[1] in EXTS:
            try:
                with open(os.path.join(dirpath, fn), encoding="utf-8", errors="ignore") as f:
                    chars.update(f.read())
            except Exception:
                pass

base = "".join(chr(c) for c in range(0x20, 0x7F))
base += "，。！？、；：“”‘’（）《》【】…—～·％＃＠＆＊"
chars.update(base)

for hi in range(0xB0, 0xF8):
    for lo in range(0xA1, 0xFF):
        try:
            chars.add(bytes([hi, lo]).decode("gb2312"))
        except Exception:
            pass

chars = {c for c in chars if c.isprintable() or c == " "}
os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
with open(args.out, "w", encoding="utf-8") as f:
    f.write("".join(sorted(chars)))
print(f"[collect_chars] collected {len(chars)} chars -> {args.out}")
""".trimIndent()

val subsetFonts = tasks.register("subsetFonts") {
    group = "build"
    description = "Subset fonts to only characters used by the project"

    inputs.files(fileTree(fontSourceDir) {
        include("**/*.ttf", "**/*.otf")
    })
    inputs.files(rootProject.fileTree(rootProject.projectDir) {
        include(
            "**/*.xml", "**/*.java", "**/*.kt", "**/*.kts", "**/*.gradle",
            "**/*.properties", "**/*.json", "**/*.html", "**/*.js",
            "**/*.txt", "**/*.md"
        )
        exclude(
            "**/build/**", "**/.git/**", "**/.gradle/**", "**/.idea/**",
            "**/node_modules/**", "**/.cxx/**", "**/generated/**", "**/font-source/**"
        )
    })
    outputs.dir(generatedFontResDir)
    outputs.file(fontCharsFile)

    doLast {
        val outResDir = generatedFontResDir.get().asFile
        val outFontDir = File(outResDir, "font")
        if (outFontDir.exists()) outFontDir.deleteRecursively()
        outFontDir.mkdirs()

        if (!fontSourceDir.exists()) {
            logger.lifecycle("subsetFonts: ${fontSourceDir} 不存在，跳过")
            return@doLast
        }

        val fonts = fontSourceDir.listFiles()?.filter {
            it.isFile && (it.name.endsWith(".ttf", true) || it.name.endsWith(".otf", true))
        } ?: emptyList()

        if (fonts.isEmpty()) {
            logger.lifecycle("subsetFonts: ${fontSourceDir} 里没有 ttf/otf，跳过")
            return@doLast
        }

        val pyFile = layout.buildDirectory.file("tmp/collect_chars.py").get().asFile
        pyFile.parentFile.mkdirs()
        pyFile.writeText(collectCharsPython)

        val charsOut = fontCharsFile.get().asFile
        charsOut.parentFile.mkdirs()

        var pythonOk = true
        try {
            runCmd(
                listOf(
                    "python3",
                    pyFile.absolutePath,
                    "--root", rootProject.projectDir.absolutePath,
                    "--out", charsOut.absolutePath
                ),
                rootProject.projectDir
            )
        } catch (e: Exception) {
            pythonOk = false
            logger.warn("subsetFonts: python3 执行失败，回退为直接复制原文体: ${e.message}")
        }

        var hasFontTools = false
        if (pythonOk) {
            try {
                val p = ProcessBuilder("python3", "-c", "import fontTools")
                    .redirectErrorStream(true).start()
                p.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                hasFontTools = p.waitFor() == 0
            } catch (_: Exception) {
            }
        }

        if (!pythonOk || !hasFontTools) {
            logger.warn("subsetFonts: 未检测到可用的 python3/fontTools，回退为直接复制原文体（不裁剪）")
            fonts.forEach { font ->
                val out = File(outFontDir, font.name.lowercase())
                font.copyTo(out, overwrite = true)
                logger.lifecycle("subsetFonts: ${font.name} 已复制（未裁剪）")
            }
            return@doLast
        }

        fonts.forEach { font ->
            val outName = font.name.lowercase()
            val out = File(outFontDir, outName)
            runCmd(
                listOf(
                    "python3", "-m", "fontTools.subset", font.absolutePath,
                    "--text-file=${charsOut.absolutePath}",
                    "--output-file=${out.absolutePath}",
                    "--layout-features=*",
                    "--no-hinting",
                    "--desubroutinize",
                    "--name-IDs=*",
                    "--drop-tables+=FFTM"
                ),
                rootProject.projectDir
            )
            logger.lifecycle(
                "subsetFonts: $outName ${font.length() / 1024}KB -> ${out.length() / 1024}KB"
            )
        }
    }
}
// ========== 字体子集化配置结束 ==========

android {
    namespace = "cn.ltingyuanfang.simunlockmoudle"
    compileSdk = 37

    // disable linter
    lint {
        checkReleaseBuilds = false
    }

    defaultConfig {
        applicationId = "cn.ltingyuanfang.simunlockmoudle"
        minSdk = 33
        targetSdk = 37
        versionCode = 27
        versionName = "3.6"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        getByName("debug") {
            enableV3Signing = true
            enableV4Signing = true
        }

        if (hasValidSigningProps) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")

                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }

        release {
            if (hasValidSigningProps) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        viewBinding = true
        aidl = true
    }

    packaging {
        resources {
            excludes.add("/META-INF/{AL2.0,LGPL2.1}")
            excludes.add("META-INF/kotlinx_coroutines_core.version")

            pickFirsts.add("nonJvmMain/default/linkdata/package_androidx/0_androidx.knm")
            pickFirsts.add("nonJvmMain/default/linkdata/root_package/0_.knm")
            pickFirsts.add("nonJvmMain/default/linkdata/module")

            pickFirsts.add("nativeMain/default/linkdata/root_package/0_.knm")
            pickFirsts.add("nativeMain/default/linkdata/module")

            pickFirsts.add("commonMain/default/linkdata/root_package/0_.knm")
            pickFirsts.add("commonMain/default/linkdata/module")
            pickFirsts.add("commonMain/default/linkdata/package_androidx/0_androidx.knm")

            pickFirsts.add("META-INF/kotlin-project-structure-metadata.json")

            merges.add("commonMain/default/manifest")
            merges.add("nonJvmMain/default/manifest")
            merges.add("nativeMain/default/manifest")
        }
    }

    sourceSets {
        getByName("main") {
            // 把生成目录注入资源合并，@font/noto_sans_sc 照常可用
            res.srcDir(generatedFontResDir.get().asFile)
        }
    }

    configurations.all {
        resolutionStrategy {
            force("org.jetbrains.kotlin:kotlin-stdlib:2.3.21")
            force("org.jetbrains.kotlin:kotlin-stdlib-jdk7:2.3.21")
            force("org.jetbrains.kotlin:kotlin-stdlib-jdk8:2.3.21")

            force("androidx.collection:collection:1.4.2")
            force("androidx.annotation:annotation:1.8.1")
            force("androidx.core:core-ktx:1.12.0")
            force("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
            force("androidx.collection:collection-ktx:1.4.2")
        }
    }
}

tasks.withType<JavaCompile> {
    options.compilerArgs.add("-Xlint:deprecation")
}

tasks.configureEach {
    if (name == "preBuild" || (name.startsWith("pre") && name.endsWith("Build"))) {
        dependsOn(subsetFonts)
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("io.github.libxposed:service:102.0.0")
    implementation("com.google.android.material:material:1.9.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
}