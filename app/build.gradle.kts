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
val fontMonoCharsFile = layout.buildDirectory.file("generated/font-chars-mono.txt")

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

fun sanitizeFontBaseName(name: String): String {
    return name.substringBeforeLast('.')
        .lowercase()
        .replace('-', '_')
        .replace(' ', '_')
        .replace('.', '_')
}

fun getTtcFontCount(ttcFile: File): Int {
    val p = ProcessBuilder(
        "python3", "-c",
        "import sys; from fontTools.ttLib import TTCollection; print(len(TTCollection(sys.argv[1]).fonts))",
        ttcFile.absolutePath
    ).redirectErrorStream(true).start()
    val out = p.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
    val code = p.waitFor()
    return if (code == 0) out.lines().lastOrNull()?.toIntOrNull() ?: 1 else 1
}

fun subsetOneFont(
    inputFile: File,
    fontNumber: Int?,
    charsFile: File,
    outFile: File,
    isOtf: Boolean
) {
    val cmd = mutableListOf(
        "python3", "-m", "fontTools.subset", inputFile.absolutePath
    )
    if (fontNumber != null) {
        cmd.add("--font-number=$fontNumber")
    }
    cmd.addAll(
        listOf(
            "--text-file=${charsFile.absolutePath}",
            "--output-file=${outFile.absolutePath}",
            "--layout-features=*",
            "--name-IDs=*",
            "--drop-tables+=FFTM"
        )
    )
    if (isOtf) {
        cmd.add("--desubroutinize")
    }
    runCmd(cmd, inputFile.parentFile ?: File("."))
}

val collectCharsPython = """
import os, argparse
parser = argparse.ArgumentParser()
parser.add_argument("--root", default=".")
parser.add_argument("--out", required=True)
parser.add_argument("--out-mono", required=True)
args = parser.parse_args()

EXTS = {".xml", ".java", ".kt", ".kts", ".gradle", ".properties",
        ".json", ".html", ".js", ".txt", ".md"}
SKIP_DIRS = {"build", ".git", ".gradle", ".idea", "node_modules", ".cxx", "generated", "font-source"}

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

base_ascii = "".join(chr(c) for c in range(0x20, 0x7F))
base_punct = "，。！？、；：“”‘’（）《》【】…—～·％＃＠＆＊"

chars.update(base_ascii)
chars.update(base_punct)

for hi in range(0xB0, 0xF8):
    for lo in range(0xA1, 0xFF):
        try:
            chars.add(bytes([hi, lo]).decode("gb2312"))
        except Exception:
            pass

chars = {c for c in chars if c.isprintable() or c == " "}
mono_chars = set(base_ascii)
mono_chars.update(base_punct)

os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
with open(args.out, "w", encoding="utf-8") as f:
    f.write("".join(sorted(chars)))

os.makedirs(os.path.dirname(os.path.abspath(args.out_mono)), exist_ok=True)
with open(args.out_mono, "w", encoding="utf-8") as f:
    f.write("".join(sorted(mono_chars)))

print(f"[collect_chars] full={len(chars)} -> {args.out}")
print(f"[collect_chars] mono={len(mono_chars)} -> {args.out_mono}")
""".trimIndent()

val subsetFonts = tasks.register("subsetFonts") {
    group = "build"
    description = "Subset fonts to only characters used by the project"

    inputs.files(fileTree(fontSourceDir) {
        include("**/*.ttf", "**/*.otf", "**/*.ttc")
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
    outputs.file(fontMonoCharsFile)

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
            it.isFile && (
                    it.name.endsWith(".ttf", true) ||
                            it.name.endsWith(".otf", true) ||
                            it.name.endsWith(".ttc", true)
                    )
        } ?: emptyList()

        if (fonts.isEmpty()) {
            logger.lifecycle("subsetFonts: ${fontSourceDir} 里没有 ttf/otf/ttc，跳过")
            return@doLast
        }

        val pyFile = layout.buildDirectory.file("tmp/collect_chars.py").get().asFile
        pyFile.parentFile.mkdirs()
        pyFile.writeText(collectCharsPython)

        val charsOut = fontCharsFile.get().asFile
        val monoCharsOut = fontMonoCharsFile.get().asFile
        charsOut.parentFile.mkdirs()
        monoCharsOut.parentFile.mkdirs()

        var pythonOk = true
        try {
            runCmd(
                listOf(
                    "python3",
                    pyFile.absolutePath,
                    "--root", rootProject.projectDir.absolutePath,
                    "--out", charsOut.absolutePath,
                    "--out-mono", monoCharsOut.absolutePath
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
                val base = sanitizeFontBaseName(font.name)
                val ext = font.extension.lowercase()
                val out = File(outFontDir, "$base.$ext")
                font.copyTo(out, overwrite = true)
                logger.lifecycle("subsetFonts: ${font.name} 已复制为 ${out.name}（未裁剪）")
            }
            return@doLast
        }

        fonts.forEach { font ->
            val base = sanitizeFontBaseName(font.name)
            val ext = font.extension.lowercase()

            if (ext == "ttc") {
                val count = getTtcFontCount(font)
                for (i in 0 until count) {
                    // 文泉微米黑 TTC 约定：index 0 为比例版，index 1 为等宽版
                    val isMono = (i == 1)
                    val outBase = if (isMono) {
                        if (base.endsWith("_mono")) base else "${base}_mono"
                    } else {
                        base
                    }
                    val out = File(outFontDir, "$outBase.ttf")
                    subsetOneFont(
                        inputFile = font,
                        fontNumber = i,
                        charsFile = if (isMono) monoCharsOut else charsOut,
                        outFile = out,
                        isOtf = false
                    )
                    logger.lifecycle(
                        "subsetFonts: ${font.name}[#$i] -> ${out.name} " +
                                "${font.length() / 1024}KB(source) -> ${out.length() / 1024}KB"
                    )
                }
            } else {
                val isMono = base.contains("mono")
                val outName = "$base.$ext"
                val out = File(outFontDir, outName)
                subsetOneFont(
                    inputFile = font,
                    fontNumber = null,
                    charsFile = if (isMono) monoCharsOut else charsOut,
                    outFile = out,
                    isOtf = (ext == "otf")
                )
                logger.lifecycle(
                    "subsetFonts: $outName ${font.length() / 1024}KB -> ${out.length() / 1024}KB"
                )
            }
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
        versionCode = 29
        versionName = "3.8"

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
            enableV1Signing = false
            enableV2Signing = false
            enableV3Signing = true
            enableV4Signing = true
        }

        if (hasValidSigningProps) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                 enableV1Signing = false
                enableV2Signing = false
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
            // 生成后的字体资源：@font/wqy_microhei 与 @font/wqy_microhei_mono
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