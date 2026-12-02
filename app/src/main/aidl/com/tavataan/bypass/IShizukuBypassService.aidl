package com.tavataan.bypass;

interface IShizukuBypassService {
    boolean isAlive();
    String setPassThrough(int value);
    String installHelperApk(in byte[] apkBytes, String helperPkg);
    void destroy();
}
