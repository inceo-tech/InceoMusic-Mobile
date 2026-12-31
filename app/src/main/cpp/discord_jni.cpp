#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>
#include <atomic>
#include <cstring>
#include <string>

#include "cdiscord.h"

#define LOG_TAG "DiscordJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {
void* g_sdk_handle = nullptr;
Discord_Client g_client{};
bool g_client_initialized = false;
bool g_client_ready = false;
std::atomic<int> g_last_presence_result{0};

template <typename T>
T load_sym(const char* name) {
    if (!g_sdk_handle) return nullptr;
    return reinterpret_cast<T>(dlsym(g_sdk_handle, name));
}

void on_status_changed(Discord_Client_Status status, Discord_Client_Error error, int32_t errorDetail, void* /* userData */) {
    g_client_ready = (status == Discord_Client_Status_Ready);
    LOGI("Discord_Client status=%d error=%d detail=%d", static_cast<int>(status), static_cast<int>(error), errorDetail);
}

void on_token_updated(Discord_ClientResult* result, void* /* userData */) {
    auto fn_connect = load_sym<decltype(&Discord_Client_Connect)>("Discord_Client_Connect");
    if (fn_connect && g_client_initialized) {
        fn_connect(&g_client);
        LOGI("Discord_Client_Connect called from UpdateToken callback (result=%p)", static_cast<void*>(result));
    }
    auto fn_drop = load_sym<decltype(&Discord_ClientResult_Drop)>("Discord_ClientResult_Drop");
    if (result && fn_drop) {
        fn_drop(result);
    }
}

Discord_String make_discord_string(const std::string& s, std::string& storage) {
    storage = s;
    return Discord_String{
        reinterpret_cast<uint8_t*>(storage.empty() ? nullptr : &storage[0]),
        storage.size(),
    };
}

void on_presence_updated(Discord_ClientResult* result, void* /* user_data */) {
    auto fn_ok = load_sym<decltype(&Discord_ClientResult_Successful)>("Discord_ClientResult_Successful");
    auto fn_err_code = load_sym<decltype(&Discord_ClientResult_ErrorCode)>("Discord_ClientResult_ErrorCode");
    auto fn_err = load_sym<decltype(&Discord_ClientResult_Error)>("Discord_ClientResult_Error");
    auto fn_free = load_sym<decltype(&Discord_Free)>("Discord_Free");
    auto fn_drop = load_sym<decltype(&Discord_ClientResult_Drop)>("Discord_ClientResult_Drop");
    bool ok = (result && fn_ok) ? fn_ok(result) : false;
    int32_t code = (result && fn_err_code) ? fn_err_code(result) : -1;
    std::string errMsg;
    if (result && fn_err && !ok) {
        Discord_String ds{};
        fn_err(result, &ds);
        if (ds.ptr && ds.size > 0) {
            errMsg.assign(reinterpret_cast<const char*>(ds.ptr), ds.size);
        }
        if (ds.ptr && fn_free) {
            fn_free(ds.ptr);
        }
    }
    g_last_presence_result.store(ok ? 1 : -1);
    LOGI("on_presence_updated: ok=%d code=%d err=%s", ok ? 1 : 0, code, errMsg.c_str());
    if (result && fn_drop) {
        fn_drop(result);
    }
}
} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_discord_socialsdk_DiscordJniBridge_nativeInit(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong application_id
) {
    if (application_id == 0) {
        LOGE("Discord Application ID is not configured");
        return JNI_FALSE;
    }
    if (!g_sdk_handle) {
        g_sdk_handle = dlopen("libdiscord_partner_sdk.so", RTLD_LAZY | RTLD_NOLOAD);
        if (!g_sdk_handle) {
            LOGE("libdiscord_partner_sdk.so not loaded yet");
            return JNI_FALSE;
        }
    }
    if (!g_client_initialized) {
        auto fn_init = load_sym<decltype(&Discord_Client_Init)>("Discord_Client_Init");
        auto fn_set_app = load_sym<decltype(&Discord_Client_SetApplicationId)>("Discord_Client_SetApplicationId");
        if (!fn_init || !fn_set_app) {
            LOGE("Failed to resolve Discord_Client_* symbols");
            return JNI_FALSE;
        }
        auto fn_status_cb = load_sym<decltype(&Discord_Client_SetStatusChangedCallback)>("Discord_Client_SetStatusChangedCallback");
        fn_init(&g_client);
        fn_set_app(&g_client, static_cast<uint64_t>(application_id));
        if (fn_status_cb) {
            fn_status_cb(&g_client, on_status_changed, nullptr, nullptr);
        }
        g_client_initialized = true;
        LOGI("Discord_Client initialized (appId=%lld)", static_cast<long long>(application_id));
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_discord_socialsdk_DiscordJniBridge_nativeUpdateToken(
    JNIEnv* env,
    jclass /* clazz */,
    jbyteArray token_bytes
) {
    if (!g_client_initialized || !token_bytes) return;
    auto fn_update = load_sym<decltype(&Discord_Client_UpdateToken)>("Discord_Client_UpdateToken");
    if (!fn_update) return;
    jsize len = env->GetArrayLength(token_bytes);
    if (len <= 0) return;
    std::string s_token(static_cast<size_t>(len), '\0');
    env->GetByteArrayRegion(token_bytes, 0, len, reinterpret_cast<jbyte*>(&s_token[0]));
    std::string buf_token;
    Discord_String ds_token = make_discord_string(s_token, buf_token);
    fn_update(&g_client, Discord_AuthorizationTokenType_Bearer, ds_token, on_token_updated, nullptr, nullptr);
}

JNIEXPORT jboolean JNICALL
Java_com_discord_socialsdk_DiscordJniBridge_nativeIsReady(
    JNIEnv* /* env */,
    jclass /* clazz */
) {
    return g_client_ready ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_discord_socialsdk_DiscordJniBridge_nativeSetActivity(
    JNIEnv* env,
    jclass /* clazz */,
    jbyteArray title,
    jbyteArray artist,
    jbyteArray album,
    jbyteArray app_name,
    jbyteArray large_image_url,
    jbyteArray small_image_url,
    jbyteArray small_text,
    jbyteArray details_url,
    jbyteArray state_url,
    jbyteArray large_url,
    jbyteArray button_label,
    jbyteArray button_url,
    jbyteArray button2_label,
    jbyteArray button2_url,
    jlong start_timestamp_ms,
    jlong end_timestamp_ms,
    jint status_display_type,
    jboolean is_playing
) {
    if (!g_sdk_handle || !g_client_initialized) return;

    auto fn_act_init = load_sym<decltype(&Discord_Activity_Init)>("Discord_Activity_Init");
    auto fn_act_drop = load_sym<decltype(&Discord_Activity_Drop)>("Discord_Activity_Drop");
    auto fn_set_type = load_sym<decltype(&Discord_Activity_SetType)>("Discord_Activity_SetType");
    auto fn_set_name = load_sym<decltype(&Discord_Activity_SetName)>("Discord_Activity_SetName");
    auto fn_set_status_display = load_sym<decltype(&Discord_Activity_SetStatusDisplayType)>("Discord_Activity_SetStatusDisplayType");
    auto fn_set_details = load_sym<decltype(&Discord_Activity_SetDetails)>("Discord_Activity_SetDetails");
    auto fn_set_details_url = load_sym<decltype(&Discord_Activity_SetDetailsUrl)>("Discord_Activity_SetDetailsUrl");
    auto fn_set_state = load_sym<decltype(&Discord_Activity_SetState)>("Discord_Activity_SetState");
    auto fn_set_state_url = load_sym<decltype(&Discord_Activity_SetStateUrl)>("Discord_Activity_SetStateUrl");
    auto fn_set_assets = load_sym<decltype(&Discord_Activity_SetAssets)>("Discord_Activity_SetAssets");
    auto fn_set_ts = load_sym<decltype(&Discord_Activity_SetTimestamps)>("Discord_Activity_SetTimestamps");
    auto fn_assets_init = load_sym<decltype(&Discord_ActivityAssets_Init)>("Discord_ActivityAssets_Init");
    auto fn_assets_drop = load_sym<decltype(&Discord_ActivityAssets_Drop)>("Discord_ActivityAssets_Drop");
    auto fn_assets_img = load_sym<decltype(&Discord_ActivityAssets_SetLargeImage)>("Discord_ActivityAssets_SetLargeImage");
    auto fn_assets_large_url = load_sym<decltype(&Discord_ActivityAssets_SetLargeUrl)>("Discord_ActivityAssets_SetLargeUrl");
    auto fn_assets_small_img = load_sym<decltype(&Discord_ActivityAssets_SetSmallImage)>("Discord_ActivityAssets_SetSmallImage");
    auto fn_assets_small_txt = load_sym<decltype(&Discord_ActivityAssets_SetSmallText)>("Discord_ActivityAssets_SetSmallText");
    auto fn_assets_txt = load_sym<decltype(&Discord_ActivityAssets_SetLargeText)>("Discord_ActivityAssets_SetLargeText");
    auto fn_ts_init = load_sym<decltype(&Discord_ActivityTimestamps_Init)>("Discord_ActivityTimestamps_Init");
    auto fn_ts_drop = load_sym<decltype(&Discord_ActivityTimestamps_Drop)>("Discord_ActivityTimestamps_Drop");
    auto fn_ts_start = load_sym<decltype(&Discord_ActivityTimestamps_SetStart)>("Discord_ActivityTimestamps_SetStart");
    auto fn_ts_end = load_sym<decltype(&Discord_ActivityTimestamps_SetEnd)>("Discord_ActivityTimestamps_SetEnd");
    auto fn_btn_init = load_sym<decltype(&Discord_ActivityButton_Init)>("Discord_ActivityButton_Init");
    auto fn_btn_drop = load_sym<decltype(&Discord_ActivityButton_Drop)>("Discord_ActivityButton_Drop");
    auto fn_btn_label = load_sym<decltype(&Discord_ActivityButton_SetLabel)>("Discord_ActivityButton_SetLabel");
    auto fn_btn_url = load_sym<decltype(&Discord_ActivityButton_SetUrl)>("Discord_ActivityButton_SetUrl");
    auto fn_add_btn = load_sym<decltype(&Discord_Activity_AddButton)>("Discord_Activity_AddButton");
    auto fn_update = load_sym<decltype(&Discord_Client_UpdateRichPresence)>("Discord_Client_UpdateRichPresence");

    if (!fn_act_init || !fn_set_type || !fn_update) return;

    auto to_std = [env](jbyteArray arr) -> std::string {
        if (!arr) return "";
        jsize len = env->GetArrayLength(arr);
        if (len <= 0) return "";
        std::string out(static_cast<size_t>(len), '\0');
        env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte*>(&out[0]));
        return out;
    };

    std::string s_title = to_std(title);
    std::string s_artist = to_std(artist);
    std::string s_album = to_std(album);
    std::string s_app_name = to_std(app_name);
    std::string s_img = to_std(large_image_url);
    std::string s_small_img = to_std(small_image_url);
    std::string s_small_txt = to_std(small_text);
    std::string s_details_url = to_std(details_url);
    std::string s_state_url = to_std(state_url);
    std::string s_large_url = to_std(large_url);
    std::string s_btn_label = to_std(button_label);
    std::string s_btn_url = to_std(button_url);
    std::string s_btn2_label = to_std(button2_label);
    std::string s_btn2_url = to_std(button2_url);

    Discord_Activity activity{};
    fn_act_init(&activity);
    fn_set_type(&activity, Discord_ActivityTypes_Listening);
    if (fn_set_status_display) {
        auto sdt = static_cast<Discord_StatusDisplayTypes>(status_display_type);
        fn_set_status_display(&activity, &sdt);
    }

    std::string buf_details, buf_state, buf_name, buf_durl, buf_surl;
    if (!s_app_name.empty() && fn_set_name) {
        fn_set_name(&activity, make_discord_string(s_app_name, buf_name));
    }
    if (!s_title.empty() && fn_set_details) {
        Discord_String d = make_discord_string(s_title, buf_details);
        fn_set_details(&activity, &d);
    }
    if (!s_details_url.empty() && fn_set_details_url) {
        Discord_String du = make_discord_string(s_details_url, buf_durl);
        fn_set_details_url(&activity, &du);
    }
    if (!s_artist.empty() && fn_set_state) {
        Discord_String st = make_discord_string(s_artist, buf_state);
        fn_set_state(&activity, &st);
    }
    if (!s_state_url.empty() && fn_set_state_url) {
        Discord_String su = make_discord_string(s_state_url, buf_surl);
        fn_set_state_url(&activity, &su);
    }

    if ((!s_img.empty() || !s_small_img.empty() || !s_small_txt.empty() || !s_large_url.empty()) && fn_set_assets && fn_assets_init) {
        Discord_ActivityAssets assets{};
        fn_assets_init(&assets);
        std::string buf_img, buf_small, buf_small_txt, buf_txt, buf_lurl;
        if (!s_img.empty() && fn_assets_img) {
            Discord_String di = make_discord_string(s_img, buf_img);
            fn_assets_img(&assets, &di);
        }
        if (!s_large_url.empty() && fn_assets_large_url) {
            Discord_String dl = make_discord_string(s_large_url, buf_lurl);
            fn_assets_large_url(&assets, &dl);
        }
        if (!s_small_img.empty() && fn_assets_small_img) {
            Discord_String ds = make_discord_string(s_small_img, buf_small);
            fn_assets_small_img(&assets, &ds);
        }
        if (!s_small_txt.empty() && fn_assets_small_txt) {
            Discord_String dst = make_discord_string(s_small_txt, buf_small_txt);
            fn_assets_small_txt(&assets, &dst);
        }
        if (!s_album.empty() && fn_assets_txt) {
            Discord_String dt = make_discord_string(s_album, buf_txt);
            fn_assets_txt(&assets, &dt);
        }
        fn_set_assets(&activity, &assets);
        if (fn_assets_drop) fn_assets_drop(&assets);
    }

    if (start_timestamp_ms > 0 && fn_set_ts && fn_ts_init && fn_ts_start) {
        Discord_ActivityTimestamps ts{};
        fn_ts_init(&ts);
        fn_ts_start(&ts, static_cast<uint64_t>(start_timestamp_ms / 1000));
        if (end_timestamp_ms > 0 && fn_ts_end) {
            fn_ts_end(&ts, static_cast<uint64_t>(end_timestamp_ms / 1000));
        }
        fn_set_ts(&activity, &ts);
        if (fn_ts_drop) fn_ts_drop(&ts);
    }

    if (!s_btn_label.empty() && !s_btn_url.empty() && fn_btn_init && fn_btn_label && fn_btn_url && fn_add_btn) {
        Discord_ActivityButton btn{};
        fn_btn_init(&btn);
        std::string buf_lbl, buf_url;
        fn_btn_label(&btn, make_discord_string(s_btn_label, buf_lbl));
        fn_btn_url(&btn, make_discord_string(s_btn_url, buf_url));
        fn_add_btn(&activity, &btn);
        if (fn_btn_drop) fn_btn_drop(&btn);
    }

    if (!s_btn2_label.empty() && !s_btn2_url.empty() && fn_btn_init && fn_btn_label && fn_btn_url && fn_add_btn) {
        Discord_ActivityButton btn2{};
        fn_btn_init(&btn2);
        std::string buf_lbl2, buf_url2;
        fn_btn_label(&btn2, make_discord_string(s_btn2_label, buf_lbl2));
        fn_btn_url(&btn2, make_discord_string(s_btn2_url, buf_url2));
        fn_add_btn(&activity, &btn2);
        if (fn_btn_drop) fn_btn_drop(&btn2);
    }

    fn_update(&g_client, &activity, on_presence_updated, nullptr, nullptr);
    if (fn_act_drop) fn_act_drop(&activity);
}

JNIEXPORT void JNICALL
Java_com_discord_socialsdk_DiscordJniBridge_nativeClearActivity(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    if (!g_sdk_handle || !g_client_initialized) return;
    auto fn_clear = load_sym<decltype(&Discord_Client_ClearRichPresence)>("Discord_Client_ClearRichPresence");
    if (fn_clear) fn_clear(&g_client);
}

JNIEXPORT jint JNICALL
Java_com_discord_socialsdk_DiscordJniBridge_nativeConsumePresenceResult(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    return static_cast<jint>(g_last_presence_result.exchange(0));
}

JNIEXPORT void JNICALL
Java_com_discord_socialsdk_DiscordJniBridge_nativeRunCallbacks(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    if (!g_sdk_handle || !g_client_initialized) return;
    auto fn_run = load_sym<decltype(&Discord_RunCallbacks)>("Discord_RunCallbacks");
    if (fn_run) fn_run();
}

JNIEXPORT void JNICALL
Java_com_discord_socialsdk_DiscordJniBridge_nativeDispose(
    JNIEnv* /* env */,
    jobject /* thiz */
) {
    if (g_client_initialized) {
        auto fn_drop = load_sym<decltype(&Discord_Client_Drop)>("Discord_Client_Drop");
        if (fn_drop) fn_drop(&g_client);
        g_client_initialized = false;
    }
    g_client_ready = false;
    g_last_presence_result.store(0);
    g_sdk_handle = nullptr;
}

} // extern "C"
