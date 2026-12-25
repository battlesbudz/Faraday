#include <jni.h>
#include <dlfcn.h>
#include <sys/auxv.h>
#include <asm/hwcap.h>
#include <memory>
#include <mutex>
#include <string>
#include <vector>
#include "phonon.h"

namespace {
using Load = phonon_model* (*)(const char*, const phonon_options*);
using Free = void (*)(phonon_model*);
using Describe = const char* (*)(const phonon_model*);
using Transcribe = int (*)(phonon_model*, const void*, size_t, int, int, int, phonon_result**);
using ResultFree = void (*)(phonon_result*);
using StreamOpen = phonon_stream* (*)(phonon_model*);
using StreamFeed = int (*)(phonon_stream*, const void*, size_t, int, int, int, const phonon_event**, int*);
using StreamClose = int (*)(phonon_stream*, const phonon_event**, int*);
using StreamTranscript = const char* (*)(const phonon_stream*);
using StreamFree = void (*)(phonon_stream*);
using LastError = const char* (*)();
struct Api { void* so{}; Load load{}; Free free{}; Describe describe{}; Transcribe transcribe{}; ResultFree resultFree{}; LastError lastError{};
    StreamOpen open{}; StreamFeed feed{}; StreamClose close{}; StreamTranscript transcript{}; StreamFree streamFree{}; } api;
std::mutex apiMutex;
std::string lastError = "libphonon unavailable";
std::string selectedRuntime = "unknown";
const char* runtimeLeaf(bool dotprod) { return dotprod ? "libphonon.so" : "libphonon-base.so"; }
struct Model { phonon_model* value{}; ~Model() { if (value) api.free(value); } };
struct Stream { std::shared_ptr<Model> model; phonon_stream* value{}; bool closed{}; ~Stream() { if (value) api.streamFree(value); } };
template<class T> bool symbol(T& out, const char* name) { out = reinterpret_cast<T>(dlsym(api.so, name)); return out != nullptr; }
bool loadApi(const std::string& dir) {
    std::lock_guard<std::mutex> guard(apiMutex);
    if (api.so) return true;
    const bool dotprod = (getauxval(AT_HWCAP) & HWCAP_ASIMDDP) != 0;
    const char* leaf = runtimeLeaf(dotprod);
    selectedRuntime = dotprod ? "dotprod" : "base-neon";
    const std::string path = dir + "/" + leaf;
    api.so = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!api.so) { lastError = "cannot load selected Phonon runtime"; return false; }
    if (!symbol(api.load,"phonon_load") || !symbol(api.free,"phonon_free") || !symbol(api.describe,"phonon_describe") ||
        !symbol(api.transcribe,"phonon_transcribe") || !symbol(api.resultFree,"phonon_result_free") || !symbol(api.lastError,"phonon_last_error") ||
        !symbol(api.open,"phonon_stream_open") || !symbol(api.feed,"phonon_stream_feed") || !symbol(api.close,"phonon_stream_close") ||
        !symbol(api.transcript,"phonon_stream_transcript") || !symbol(api.streamFree,"phonon_stream_free")) {
        lastError = "libphonon ABI is incomplete"; dlclose(api.so); api = {}; return false;
    }
    return true;
}
std::string err() { const char* p = api.lastError ? api.lastError() : nullptr; return p && *p ? p : "libphonon operation failed"; }
jstring js(JNIEnv* e, const char* s) { return e->NewStringUTF(s ? s : ""); }
}

extern "C" JNIEXPORT jlong JNICALL Java_com_battlesbudz_jarvis_v2_voice_PhononNative_nativeLoad(JNIEnv* env,jclass,jstring modelDir) {
    Dl_info info{}; dladdr(static_cast<void*>(&api), &info);
    std::string libdir = info.dli_fname ? info.dli_fname : "";
    const auto slash = libdir.find_last_of('/'); libdir = slash == std::string::npos ? "." : libdir.substr(0, slash);
    const char* m=env->GetStringUTFChars(modelDir,nullptr);
    bool ok=loadApi(libdir);
    if (!ok) { env->ReleaseStringUTFChars(modelDir,m); return 0; }
    auto model=std::make_shared<Model>(); model->value=api.load(m,nullptr); env->ReleaseStringUTFChars(modelDir,m);
    if (!model->value) { lastError=err(); return 0; }
    return reinterpret_cast<jlong>(new std::shared_ptr<Model>(std::move(model)));
}
extern "C" JNIEXPORT jstring JNICALL Java_com_battlesbudz_jarvis_v2_voice_PhononNative_nativeDescribe(JNIEnv* env,jclass,jlong h) {
    auto* p=reinterpret_cast<std::shared_ptr<Model>*>(h); return js(env,p&&*p?api.describe((*p)->value):"{}");
}
extern "C" JNIEXPORT void JNICALL Java_com_battlesbudz_jarvis_v2_voice_PhononNative_nativeFreeModel(JNIEnv*,jclass,jlong h) { delete reinterpret_cast<std::shared_ptr<Model>*>(h); }
extern "C" JNIEXPORT jlong JNICALL Java_com_battlesbudz_jarvis_v2_voice_PhononNative_nativeOpen(JNIEnv*,jclass,jlong h) {
    auto* p=reinterpret_cast<std::shared_ptr<Model>*>(h); if(!p||!*p)return 0;
    auto s=std::make_unique<Stream>(); s->model=*p; s->value=api.open(s->model->value); return s->value?reinterpret_cast<jlong>(s.release()):0;
}
extern "C" JNIEXPORT jobjectArray JNICALL Java_com_battlesbudz_jarvis_v2_voice_PhononNative_nativeFeed(JNIEnv* env,jclass,jlong h,jshortArray samples) {
    auto* s=reinterpret_cast<Stream*>(h); if(!s||!s->value||s->closed)return nullptr;
    jsize n=env->GetArrayLength(samples); jshort* p=env->GetShortArrayElements(samples,nullptr); if(!p)return nullptr;
    const phonon_event* events=nullptr; int count=0; int rc=api.feed(s->value,p,n,PHONON_PCM_S16,16000,1,&events,&count); env->ReleaseShortArrayElements(samples,p,JNI_ABORT);
    if(rc!=PHONON_OK)return nullptr;
    jclass cls=env->FindClass("java/lang/String"); jobjectArray out=env->NewObjectArray(count,cls,nullptr);
    for(int i=0;i<count;i++){ std::string item=(events[i].kind==PHONON_EVENT_FINAL?"F":"P"); item += events[i].text?events[i].text:""; env->SetObjectArrayElement(out,i,js(env,item.c_str())); }
    return out;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_battlesbudz_jarvis_v2_voice_PhononNative_nativeClose(JNIEnv* env,jclass,jlong h) {
    auto* s=reinterpret_cast<Stream*>(h); if(!s||!s->value)return js(env,""); std::lock_guard<std::mutex> guard(apiMutex);
    if(!s->closed){const phonon_event* e=nullptr;int n=0;if(api.close(s->value,&e,&n)!=PHONON_OK)return nullptr;s->closed=true;}
    return js(env,api.transcript(s->value));
}
extern "C" JNIEXPORT void JNICALL Java_com_battlesbudz_jarvis_v2_voice_PhononNative_nativeFreeStream(JNIEnv*,jclass,jlong h) { delete reinterpret_cast<Stream*>(h); }
extern "C" JNIEXPORT jstring JNICALL Java_com_battlesbudz_jarvis_v2_voice_PhononNative_nativeTranscribe(JNIEnv* env,jclass,jlong h,jshortArray samples) {
    auto* p=reinterpret_cast<std::shared_ptr<Model>*>(h); if(!p||!*p)return nullptr; jsize n=env->GetArrayLength(samples);jshort* pcm=env->GetShortArrayElements(samples,nullptr);if(!pcm)return nullptr;
    phonon_result* result=nullptr;int rc=api.transcribe((*p)->value,pcm,n,PHONON_PCM_S16,16000,1,&result);env->ReleaseShortArrayElements(samples,pcm,JNI_ABORT);
    if(rc!=PHONON_OK)return nullptr; jstring text=js(env,result?result->text:"");if(result)api.resultFree(result);return text;
}
extern "C" JNIEXPORT jstring JNICALL Java_com_battlesbudz_jarvis_v2_voice_PhononNative_nativeLastError(JNIEnv* env,jclass) { const std::string value=api.so?err():lastError; return js(env,value.c_str()); }
extern "C" JNIEXPORT jstring JNICALL Java_com_battlesbudz_jarvis_v2_voice_PhononNative_nativeRuntime(JNIEnv* env,jclass) { return js(env,selectedRuntime.c_str()); }
