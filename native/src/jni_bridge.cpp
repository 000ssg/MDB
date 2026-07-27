#include "ssg_mdb_jni_MdbNative.h"
#include "fragment_store.h"
#include "compressor.h"
#include "mdb_types.h"
#include "tx_manager.h"
#include <string>

// Process-global TxManager for JNI (in-process) SERVER_SIDE transactions
static mdb::TxManager g_txManager;

static std::string toString(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string result(chars);
    env->ReleaseStringUTFChars(s, chars);
    return result;
}

static mdb::FragmentPath toFragmentPath(JNIEnv* env,
    jstring snapshot, jstring ns, jstring table, jstring column, jlong fragmentId)
{
    return { toString(env, snapshot), toString(env, ns),
             toString(env, table), toString(env, column),
             static_cast<int64_t>(fragmentId) };
}

JNIEXPORT jint JNICALL Java_ssg_mdb_jni_MdbNative_save(
    JNIEnv* env, jclass,
    jstring basePath, jstring snapshot, jstring ns, jstring table, jstring column, jlong fragmentId,
    jbyteArray data, jint dataLen, jint compressionMode, jint algorithm)
{
    try {
        mdb::FileFragmentStore store(toString(env, basePath));
        auto fp = toFragmentPath(env, snapshot, ns, table, column, fragmentId);
        auto algo = static_cast<mdb::Algorithm>(algorithm);

        jbyte* bytes = env->GetByteArrayElements(data, nullptr);
        const uint8_t* raw = reinterpret_cast<const uint8_t*>(bytes);

        std::vector<uint8_t> toWrite;
        if (compressionMode == 0) { // SERVER_SIDE
            toWrite = mdb::Compressor::compress(raw, static_cast<size_t>(dataLen), algo);
        } else {
            toWrite.assign(raw, raw + dataLen);
        }
        env->ReleaseByteArrayElements(data, bytes, JNI_ABORT);

        return static_cast<jint>(store.save(fp, toWrite.data(), toWrite.size()));
    } catch (...) {
        return -100;
    }
}

JNIEXPORT jbyteArray JNICALL Java_ssg_mdb_jni_MdbNative_load(
    JNIEnv* env, jclass,
    jstring basePath, jstring snapshot, jstring ns, jstring table, jstring column, jlong fragmentId,
    jint compressionMode, jint algorithm)
{
    try {
        mdb::FileFragmentStore store(toString(env, basePath));
        auto fp = toFragmentPath(env, snapshot, ns, table, column, fragmentId);
        auto algo = static_cast<mdb::Algorithm>(algorithm);

        std::vector<uint8_t> raw = store.load(fp);
        if (raw.empty()) return nullptr;

        std::vector<uint8_t> result;
        if (compressionMode == 0) { // SERVER_SIDE: decompress
            result = mdb::Compressor::decompress(raw.data(), raw.size(), algo);
        } else {
            result = std::move(raw);
        }

        jbyteArray arr = env->NewByteArray(static_cast<jsize>(result.size()));
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(result.size()),
                                reinterpret_cast<const jbyte*>(result.data()));
        return arr;
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT jint JNICALL Java_ssg_mdb_jni_MdbNative_delete(
    JNIEnv* env, jclass,
    jstring basePath, jstring snapshot, jstring ns, jstring table, jstring column, jlong fragmentId)
{
    try {
        mdb::FileFragmentStore store(toString(env, basePath));
        auto fp = toFragmentPath(env, snapshot, ns, table, column, fragmentId);
        return static_cast<jint>(store.remove(fp));
    } catch (...) {
        return -100;
    }
}

JNIEXPORT jint JNICALL Java_ssg_mdb_jni_MdbNative_exists(
    JNIEnv* env, jclass,
    jstring basePath, jstring snapshot, jstring ns, jstring table, jstring column, jlong fragmentId)
{
    try {
        mdb::FileFragmentStore store(toString(env, basePath));
        auto fp = toFragmentPath(env, snapshot, ns, table, column, fragmentId);
        return store.exists(fp) ? 1 : 0;
    } catch (...) {
        return 0;
    }
}

JNIEXPORT jint JNICALL Java_ssg_mdb_jni_MdbNative_commitTx(
    JNIEnv* env, jclass,
    jstring jBase, jstring jTxSnap, jstring jTargetSnap)
{
    try {
        std::string basePath     = toString(env, jBase);
        std::string txSnapshot   = toString(env, jTxSnap);
        std::string targetSnap   = toString(env, jTargetSnap);
        return static_cast<jint>(g_txManager.commitTx(basePath, txSnapshot, targetSnap));
    } catch (...) {
        return -2;
    }
}

JNIEXPORT void JNICALL Java_ssg_mdb_jni_MdbNative_rollbackTx(
    JNIEnv* env, jclass,
    jstring jBase, jstring jTxSnap)
{
    try {
        std::string basePath   = toString(env, jBase);
        std::string txSnapshot = toString(env, jTxSnap);
        g_txManager.rollbackTx(basePath, txSnapshot);
    } catch (...) {
        // swallow
    }
}
