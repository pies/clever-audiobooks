// JNI for pl.ninozaur.audiobooks.library.Whisper: load a model, and tell which language is spoken
// in 16 kHz mono samples (Whisper's language detection on the first 30 seconds).
#include <algorithm>
#include <jni.h>
#include <string>
#include <vector>
#include "whisper.h"

extern "C" JNIEXPORT jlong JNICALL
Java_pl_ninozaur_audiobooks_library_Whisper_load(JNIEnv *env, jobject, jstring path) {
  const char *p = env->GetStringUTFChars(path, nullptr);
  whisper_context_params params = whisper_context_default_params();
  params.use_gpu = false;
  whisper_context *ctx = whisper_init_from_file_with_params(p, params);
  env->ReleaseStringUTFChars(path, p);
  return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_pl_ninozaur_audiobooks_library_Whisper_free(JNIEnv *, jobject, jlong ctx) {
  if (ctx) whisper_free(reinterpret_cast<whisper_context *>(ctx));
}

/** Probabilities of every language Whisper knows, by id (see langName); null on failure. */
extern "C" JNIEXPORT jfloatArray JNICALL
Java_pl_ninozaur_audiobooks_library_Whisper_detect(JNIEnv *env, jobject, jlong handle, jfloatArray pcm, jint threads) {
  auto *ctx = reinterpret_cast<whisper_context *>(handle);
  if (!ctx) return nullptr;
  jsize n = env->GetArrayLength(pcm);
  jfloat *samples = env->GetFloatArrayElements(pcm, nullptr);
  int err = whisper_pcm_to_mel(ctx, samples, n, threads);
  env->ReleaseFloatArrayElements(pcm, samples, JNI_ABORT);
  if (err != 0) return nullptr;
  std::vector<float> probs(whisper_lang_max_id() + 1, 0.0f);
  if (whisper_lang_auto_detect(ctx, 0, threads, probs.data()) < 0) return nullptr;
  jfloatArray out = env->NewFloatArray((jsize) probs.size());
  env->SetFloatArrayRegion(out, 0, (jsize) probs.size(), probs.data());
  return out;
}

/** "en", "pl", … for a language id. */
extern "C" JNIEXPORT jstring JNICALL
Java_pl_ninozaur_audiobooks_library_Whisper_langName(JNIEnv *env, jobject, jint id) {
  const char *s = whisper_lang_str(id);
  return env->NewStringUTF(s ? s : "");
}

/**
 * What is said in 16 kHz mono samples (a few seconds), in [lang] ("en", "pl", or "auto"), as UTF-8
 * bytes (Whisper can split a character across tokens, which Java strings wouldn't take). Null on failure.
 */
extern "C" JNIEXPORT jbyteArray JNICALL
Java_pl_ninozaur_audiobooks_library_Whisper_transcribe(JNIEnv *env, jobject, jlong handle, jfloatArray pcm, jstring lang, jint threads) {
  auto *ctx = reinterpret_cast<whisper_context *>(handle);
  if (!ctx) return nullptr;
  const char *l = env->GetStringUTFChars(lang, nullptr);
  std::string language(l);
  env->ReleaseStringUTFChars(lang, l);
  whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
  p.language = language.c_str();
  p.n_threads = threads;
  p.no_timestamps = true;
  p.single_segment = true;
  p.no_context = true;
  p.max_tokens = 32;
  // No retries at higher temperatures: a short announcement either comes through or doesn't.
  p.temperature_inc = 0.0f;
  p.print_progress = false;
  p.print_realtime = false;
  p.print_special = false;
  p.print_timestamps = false;
  jsize n = env->GetArrayLength(pcm);
  // The encoder works on a 30 s window; a few seconds of audio need only a part of it (50 frames a
  // second, rounded up, plus a margin). Measured on chapter starts: the same words, the encoder
  // about 6 times faster.
  int frames = (int) ((long long) n * 50 / 16000);
  p.audio_ctx = std::min(1500, ((frames + 63) / 64) * 64 + 64);
  jfloat *samples = env->GetFloatArrayElements(pcm, nullptr);
  int err = whisper_full(ctx, p, samples, n);
  env->ReleaseFloatArrayElements(pcm, samples, JNI_ABORT);
  if (err != 0) return nullptr;
  std::string out;
  for (int i = 0; i < whisper_full_n_segments(ctx); i++) out += whisper_full_get_segment_text(ctx, i);
  jbyteArray bytes = env->NewByteArray((jsize) out.size());
  env->SetByteArrayRegion(bytes, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
  return bytes;
}
