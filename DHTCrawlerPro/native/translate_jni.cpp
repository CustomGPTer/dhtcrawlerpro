// JNI bridge for uk.jj.dhtcrawler.NativeTranslator.
#include <jni.h>
#include <mutex>
#include "translate_core.h"
namespace { std::mutex lock; }
static std::string str(JNIEnv* env, jstring s) { const char* c = env->GetStringUTFChars(s, nullptr); std::string r(c); env->ReleaseStringUTFChars(s, c); return r; }
// Java's modified UTF-8 cannot carry 4-byte characters, so text crosses as UTF-8 byte arrays.
static std::string bytes(JNIEnv* env, jbyteArray a) { jsize n = env->GetArrayLength(a); std::string r(n, '\0'); env->GetByteArrayRegion(a, 0, n, reinterpret_cast<jbyte*>(&r[0])); return r; }
extern "C" {
JNIEXPORT jlong JNICALL Java_uk_jj_dhtcrawler_NativeTranslator_load(JNIEnv* env, jclass, jstring model, jstring lex, jstring vocab) {
  std::lock_guard<std::mutex> g(lock); std::string err;
  auto e = dhtc::load(str(env, model), str(env, lex), str(env, vocab), err);
  if (!e) { env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), err.c_str()); return 0; }
  return reinterpret_cast<jlong>(e);
}
JNIEXPORT jobjectArray JNICALL Java_uk_jj_dhtcrawler_NativeTranslator_translate(JNIEnv* env, jclass, jlong handle, jobjectArray texts) {
  std::lock_guard<std::mutex> g(lock);
  auto* e = reinterpret_cast<dhtc::Engine*>(handle);
  jsize n = env->GetArrayLength(texts); std::vector<std::string> in; in.reserve(n);
  for (jsize i = 0; i < n; i++) { auto b = (jbyteArray)env->GetObjectArrayElement(texts, i); in.push_back(bytes(env, b)); env->DeleteLocalRef(b); }
  std::vector<std::string> out;
  try { out = dhtc::translate(*e, in); } catch (const std::exception& ex) { env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), ex.what()); return nullptr; }
  jobjectArray result = env->NewObjectArray(n, env->FindClass("[B"), nullptr);
  for (jsize i = 0; i < n && i < (jsize)out.size(); i++) { jbyteArray b = env->NewByteArray(out[i].size()); env->SetByteArrayRegion(b, 0, out[i].size(), reinterpret_cast<const jbyte*>(out[i].data())); env->SetObjectArrayElement(result, i, b); env->DeleteLocalRef(b); }
  return result;
}
JNIEXPORT void JNICALL Java_uk_jj_dhtcrawler_NativeTranslator_free(JNIEnv*, jclass, jlong handle) {
  std::lock_guard<std::mutex> g(lock);
  dhtc::release(reinterpret_cast<dhtc::Engine*>(handle));
}
}
