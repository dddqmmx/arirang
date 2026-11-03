package asia.nana7mi.arirang.hook;

import asia.nana7mi.arirang.hook.IClipboardDecisionCallback;
import asia.nana7mi.arirang.hook.IConfigSnapshotCallback;

interface IArirangService {
    /* clipboard */
    int requestClipboardRead(String pkgName, int uid, int userId);
    void onPermissionUsed(String pkgName, int uid, int userId, String opName);

    /* config */
    long readConfigVersion(String configName);
    String readConfigSnapshot(String configName);

    /* Appended async methods preserve transaction codes of the original Binder ABI. */
    oneway void requestClipboardReadAsync(
        String pkgName,
        int uid,
        int userId,
        IClipboardDecisionCallback callback
    );
    oneway void readConfigAsync(String configName, IConfigSnapshotCallback callback);

    /*
     * Runtime status.
     *
     * Appended, never inserted: AIDL assigns transaction codes in declaration
     * order, so the six methods above keep codes 1..6 and this one gets 7. An
     * old client talking to this build is therefore still valid, which is the
     * only mismatch that happens in practice (an in-place update leaves the
     * already-loaded module classes running in system_server).
     *
     * One-way because the caller is a hook process: it may never block on the
     * manager app, and it does not act on the answer.
     */
    oneway void reportRuntimeStatus(String producer, String document);
}
