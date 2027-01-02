package com.android.inputmethod.pinyin;

/** AOSP PinyinIME 解码器（libpinyinime.so 的 JNI 注册类名写死为这个包名，类名不能改）。
 *  v4.6：去掉写死的 /data/local/tmp 加载路径，改由 PinyinEngine 从 assets 解压后 System.load。
 *  27 个方法必须齐全、方法名与签名不能动，少一个 JNI_OnLoad 就返回 -1。 */
public class PinyinDecoderService {

    public static native boolean nativeImOpenDecoder(byte[] fn_sys_dict, byte[] fn_usr_dict);
    public static native boolean nativeImOpenDecoderFd(java.io.FileDescriptor fd, long startOffset, long length, byte[] fn_usr_dict);
    public static native void nativeImSetMaxLens(int maxSpsLen, int maxHzsLen);
    public static native boolean nativeImCloseDecoder();
    public static native int nativeImSearch(byte[] pyBuf, int pyLen);
    public static native int nativeImDelSearch(int pos, boolean isPosInSplid, boolean isDeleteFront);
    public static native void nativeImResetSearch();
    public static native int nativeImAddLetter(byte ch);
    public static native String nativeImGetPyStr(boolean decoded);
    public static native int nativeImGetPyStrLen(boolean decoded);
    public static native int[] nativeImGetSplStart();
    public static native String nativeImGetChoice(int choiceId);
    public static native int nativeImChoose(int choiceId);
    public static native int nativeImCancelLastChoice();
    public static native int nativeImGetFixedLen();
    public static native String nativeImGetPredictItem(int predictNo);
    public static native int nativeImGetPredictsNum(String fixedStr);
    public static native boolean nativeImCancelInput();
    public static native boolean nativeImFlushCache();

    public static native boolean nativeSyncBegin(byte[] userdict);
    public static native boolean nativeSyncFinish();
    public static native int nativeSyncPutLemmas(String tomerge);
    public static native String nativeSyncGetLemmas();
    public static native int nativeSyncGetLastCount();
    public static native int nativeSyncGetTotalCount();
    public static native boolean nativeSyncClearLastGot();
    public static native int nativeSyncGetCapacity();
}
