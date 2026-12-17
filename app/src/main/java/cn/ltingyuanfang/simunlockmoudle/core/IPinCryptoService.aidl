package cn.ltingyuanfang.simunlockmoudle.core;

interface IPinCryptoService {
    String encryptPin(String token, int slot, String pin);
}
