#include <string>
#include <vector>
#include <mutex>
#include <condition_variable>
#include <thread>
#include <atomic>
#include <memory>
#include <optional>
#include <string_view>
#include <poll.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <jni.h>
#include <getopt.h>
#include <signal.h>
#include <stdlib.h>
#include <errno.h>

#include "android_utils.hpp"

extern "C" {
#include "byedpi/error.h"
#include "byedpi_main.h"
#include "hev-main.h"
}

#define LOG_TAG "NoZapretNative"

using namespace android_utils;

static std::atomic<JavaVM*> g_jvm{nullptr};
static std::atomic<bool> g_proxy_running{false};
static std::atomic<bool> g_tunnel_running{false};
static std::mutex g_proxy_mutex;
static std::condition_variable g_proxy_cv;
static std::mutex g_tunnel_mutex;
static std::condition_variable g_tunnel_cv;

static std::mutex g_vpn_service_mutex;
static std::unique_ptr<GlobalRef> g_vpn_service;
static jmethodID g_protect_method = nullptr;

static jclass g_app_logger_class = nullptr;
static jmethodID g_on_native_log_method = nullptr;

static pthread_key_t g_detach_key;
static std::once_flag g_detach_key_once;

static void detach_thread_destructor([[maybe_unused]] void* env_ptr) {
    JavaVM* jvm = g_jvm.load();
    if (jvm) {
        jvm->DetachCurrentThread();
    }
}

static JNIEnv* get_jni_env() {
    JavaVM* jvm = g_jvm.load();
    if (!jvm) return nullptr;

    JNIEnv* env = nullptr;
    if (jvm->GetEnv((void**)&env, JNI_VERSION_1_6) == JNI_OK) {
        return env;
    }

    std::call_once(g_detach_key_once, []{
        pthread_key_create(&g_detach_key, detach_thread_destructor);
    });

    JavaVMAttachArgs args = { JNI_VERSION_1_6, "NativeWorkerThread", nullptr };
    if (jvm->AttachCurrentThread(&env, &args) == JNI_OK && env) {
        pthread_setspecific(g_detach_key, env);
        return env;
    }

    return nullptr;
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_example_nozapret_core_ByeDpiProxy_jniIsRunning([[maybe_unused]] JNIEnv *env, [[maybe_unused]] jobject thiz) {
    return g_proxy_running.load();
}

JNIEXPORT jboolean JNICALL
Java_com_example_nozapret_core_HevSocks5Tunnel_jniIsRunning([[maybe_unused]] JNIEnv *env, [[maybe_unused]] jobject thiz) {
    return g_tunnel_running.load();
}

jint JNI_OnLoad(JavaVM *vm, [[maybe_unused]] void *reserved) {
    g_jvm.store(vm);
    JNIEnv* env = nullptr;
    if (vm->GetEnv((void**)&env, JNI_VERSION_1_6) == JNI_OK) {
        jclass local_cls = env->FindClass("com/example/nozapret/core/AppLogger");
        if (local_cls) {
            g_app_logger_class = (jclass)env->NewGlobalRef(local_cls);
            g_on_native_log_method = env->GetStaticMethodID(g_app_logger_class, "onNativeLog", "(ILjava/lang/String;Ljava/lang/String;)V");
            env->DeleteLocalRef(local_cls);
        }
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }
    log_info(LOG_TAG, "JNI_OnLoad: JavaVM and AppLogger cached");
    return JNI_VERSION_1_6;
}

extern "C" __attribute__((visibility("default")))
void android_forward_native_log(int priority, const char* tag, const char* message) {
    if (!tag || !message) return;
    JavaVM* jvm = g_jvm.load();
    if (!jvm || !g_app_logger_class || !g_on_native_log_method) return;

    JNIEnv* env = nullptr;
    // ONLY forward if current thread is ALREADY attached to JVM (GetEnv == JNI_OK).
    // NEVER call AttachCurrentThread/DetachCurrentThread on C coroutine threads.
    if (jvm->GetEnv((void**)&env, JNI_VERSION_1_6) == JNI_OK && env) {
        if (env->ExceptionCheck()) return;
        jstring jtag = env->NewStringUTF(tag);
        jstring jmsg = env->NewStringUTF(message);
        if (jtag && jmsg) {
            env->CallStaticVoidMethod(g_app_logger_class, g_on_native_log_method, (jint)priority, jtag, jmsg);
        }
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        if (jtag) env->DeleteLocalRef(jtag);
        if (jmsg) env->DeleteLocalRef(jmsg);
    }
}

__attribute__((visibility("default")))
int android_protect_tunnel_socket(int fd) {
    if (fd < 0) return -1;

    {
        std::lock_guard<std::mutex> lock(g_vpn_service_mutex);
        if (!g_vpn_service || !g_protect_method) {
            return 0;
        }
    }

    // Inspect socket to prevent protecting local/loopback/listening sockets.
    // Protecting loopback sockets causes VpnService.protect() to bind them to physical interfaces (wlan0/rmnet0),
    // which breaks internal SOCKS5 proxy communication and local UDP relays.
    union {
        struct sockaddr sa;
        struct sockaddr_in in;
        struct sockaddr_in6 in6;
    } peer_addr{}, local_addr{};
    socklen_t peer_len = sizeof(peer_addr);
    socklen_t local_len = sizeof(local_addr);

    int peer_res = getpeername(fd, &peer_addr.sa, &peer_len);
    int local_res = getsockname(fd, &local_addr.sa, &local_len);

    if (peer_res == 0) {
        if (peer_addr.sa.sa_family == AF_INET) {
            uint32_t ip = ntohl(peer_addr.in.sin_addr.s_addr);
            // 127.0.0.0/8 (loopback) or 10.1.1.1 (tun IP)
            if ((ip >> 24) == 127 || ip == 0x0A010101) {
                return 0; // Skip protecting loopback/tun peer sockets
            }
        } else if (peer_addr.sa.sa_family == AF_INET6) {
            const auto* bytes = peer_addr.in6.sin6_addr.s6_addr;
            static const uint8_t in6_loopback[16] = {0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,1};
            if (memcmp(bytes, in6_loopback, 16) == 0) return 0;
            static const uint8_t in6_v4mapped_prefix[12] = {0,0,0,0,0,0,0,0,0,0,0xFF,0xFF};
            if (memcmp(bytes, in6_v4mapped_prefix, 12) == 0 && bytes[12] == 127) return 0;
        }
    }

    if (local_res == 0) {
        if (local_addr.sa.sa_family == AF_INET) {
            uint32_t ip = ntohl(local_addr.in.sin_addr.s_addr);
            // ONLY skip if bound to an explicit loopback IP (127.0.0.1) or 10.1.1.1!
            // Do NOT skip if 0.0.0.0 (unbound socket)!
            if ((ip >> 24) == 127 || ip == 0x0A010101) {
                return 0;
            }
        } else if (local_addr.sa.sa_family == AF_INET6) {
            const auto* bytes = local_addr.in6.sin6_addr.s6_addr;
            static const uint8_t in6_loopback[16] = {0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,1};
            if (memcmp(bytes, in6_loopback, 16) == 0) return 0;
            static const uint8_t in6_v4mapped_prefix[12] = {0,0,0,0,0,0,0,0,0,0,0xFF,0xFF};
            if (memcmp(bytes, in6_v4mapped_prefix, 12) == 0 && bytes[12] == 127) return 0;
        }
    }

    JNIEnv* env = get_jni_env();
    if (!env) {
        log_error(LOG_TAG, "android_protect_tunnel_socket: Failed to get JNIEnv for fd=" + std::to_string(fd));
        return -1;
    }

    int result = 0;
    bool attempted = false;
    bool success_val = false;

    {
        std::lock_guard<std::mutex> lock(g_vpn_service_mutex);
        if (g_vpn_service && g_protect_method) {
            jobject service = g_vpn_service->get();
            if (service) {
                attempted = true;
                jboolean success = env->CallBooleanMethod(service, g_protect_method, (jint)fd);
                if (env->ExceptionCheck()) {
                    env->ExceptionDescribe();
                    env->ExceptionClear();
                    result = -1;
                } else {
                    success_val = (success == JNI_TRUE);
                    result = success_val ? 0 : -1;
                }
            }
        } else {
            result = 0;
        }
    }

    static std::atomic<uint64_t> s_protect_count{0};
    uint64_t count = ++s_protect_count;
    if (count <= 30 || count % 100 == 0) {
        std::string msg = "protect_socket: fd=" + std::to_string(fd) +
                          " attempted=" + (attempted ? "true" : "false") +
                          " success=" + (success_val ? "true" : "false") +
                          " res=" + std::to_string(result);
        log_info(LOG_TAG, msg);
    }

    return result;
}

JNIEXPORT void JNICALL
Java_com_example_nozapret_services_DpiVpnService_jniCleanup(JNIEnv *env, [[maybe_unused]] jobject thiz) {
    std::lock_guard<std::mutex> lock(g_vpn_service_mutex);
    g_vpn_service.reset();
    g_protect_method = nullptr;
    log_info(LOG_TAG, "jniCleanup (DpiVpnService): VpnService reference cleared");
}

JNIEXPORT void JNICALL
Java_com_example_nozapret_core_StrategyTester_jniCleanup([[maybe_unused]] JNIEnv *env, [[maybe_unused]] jobject thiz) {
    std::unique_lock<std::mutex> lock(g_proxy_mutex);
    if (g_proxy_running.load()) {
        log_info(LOG_TAG, "jniCleanup (StrategyTester): Proxy is currently running, skipping forced cleanup");
        return;
    }
    log_info(LOG_TAG, "jniCleanup (StrategyTester): Clearing and resetting params");
    clear_params(nullptr, nullptr);
    reset_params();
}

JNIEXPORT void JNICALL
Java_com_example_nozapret_core_ByeDpiProxy_jniCleanup([[maybe_unused]] JNIEnv *env, [[maybe_unused]] jobject thiz) {
    std::unique_lock<std::mutex> lock(g_proxy_mutex);
    if (g_proxy_running.load()) {
        log_info(LOG_TAG, "jniCleanup (ByeDpiProxy): Proxy is currently running, skipping forced cleanup");
        return;
    }
    log_info(LOG_TAG, "jniCleanup (ByeDpiProxy): Clearing and resetting params");
    clear_params(nullptr, nullptr);
    reset_params();
}

JNIEXPORT void JNICALL
Java_com_example_nozapret_services_DpiVpnService_jniSetVpnService(JNIEnv *env, [[maybe_unused]] jobject thiz, jobject vpn_service) {
    std::lock_guard<std::mutex> lock(g_vpn_service_mutex);

    g_vpn_service.reset();
    g_protect_method = nullptr;

    if (vpn_service) {
        JavaVM* jvm = g_jvm.load();
        if (!jvm) return;

        g_vpn_service = std::make_unique<GlobalRef>(jvm, env, vpn_service);
        LocalRef<jclass> local_class(env, env->GetObjectClass(vpn_service));
        if (local_class) {
            g_protect_method = env->GetMethodID(local_class.get(), "protect", "(I)Z");
        }

        if (g_protect_method) {
            log_info(LOG_TAG, "jniSetVpnService: VpnService.protect method cached");
        } else {
            log_error(LOG_TAG, "jniSetVpnService: VpnService.protect method NOT found");
        }
    }
}

JNIEXPORT jint JNICALL
Java_com_example_nozapret_core_ByeDpiProxy_jniStartProxy(JNIEnv *env, [[maybe_unused]] jobject thiz, jobjectArray args) {
    std::unique_lock<std::mutex> lock(g_proxy_mutex);

    if (g_proxy_running.load()) {
        log_warn(LOG_TAG, "jniStartProxy: Proxy currently running, stopping old instance and waiting...");
        byedpi_stop();
        int fd = server_fd;
        if (fd >= 0) shutdown(fd, SHUT_RDWR);

        bool exited = g_proxy_cv.wait_for(lock, std::chrono::milliseconds(3000), []{
            return !g_proxy_running.load();
        });

        if (!exited || g_proxy_running.load()) {
            log_error(LOG_TAG, "jniStartProxy: Timed out waiting for previous proxy instance to exit!");
            return -1;
        }
    }

    g_proxy_running.store(true);
    log_info(LOG_TAG, "jniStartProxy: Initiating byedpi_main");

    int argc = env->GetArrayLength(args);
    std::vector<std::string> arg_strings;
    arg_strings.reserve(static_cast<size_t>(argc));
    std::vector<char*> argv;
    argv.reserve(static_cast<size_t>(argc) + 1);

    for (int i = 0; i < argc; i++) {
        jstring arg = (jstring)env->GetObjectArrayElement(args, i);
        if (arg) {
            const char *str = env->GetStringUTFChars(arg, nullptr);
            if (str) {
                arg_strings.emplace_back(str);
                env->ReleaseStringUTFChars(arg, str);
            }
            env->DeleteLocalRef(arg);
        }
    }

    for (auto& s : arg_strings) {
        argv.push_back(s.data());
    }
    argv.push_back(nullptr);

    clear_params(nullptr, nullptr);
    reset_params();
#if defined(__BIONIC__) || defined(__BSD__) || defined(__FreeBSD__) || defined(__OpenBSD__) || defined(__APPLE__)
    optreset = 1;
#endif
    optind = 1;

    // Release lock before blocking call to allow jniStopProxy/jniForceClose to proceed
    lock.unlock();

    int result = -1;
    try {
        result = byedpi_main(static_cast<int>(arg_strings.size()), argv.data());
    } catch (...) {
        log_error(LOG_TAG, "jniStartProxy: Fatal error in byedpi_main");
    }

    lock.lock();
    log_info(LOG_TAG, "jniStartProxy: byedpi_main returned " + std::to_string(result));
    clear_params(nullptr, nullptr);
    reset_params();

    server_fd = -1;
    g_proxy_running.store(false);
    g_proxy_cv.notify_all();
    return result;
}

JNIEXPORT void JNICALL
Java_com_example_nozapret_core_ByeDpiProxy_jniStopProxy([[maybe_unused]] JNIEnv *env, [[maybe_unused]] jobject thiz) {
    log_info(LOG_TAG, "jniStopProxy: Calling byedpi_stop");
    byedpi_stop();
}

JNIEXPORT jint JNICALL
Java_com_example_nozapret_core_ByeDpiProxy_jniForceClose([[maybe_unused]] JNIEnv *env, [[maybe_unused]] jobject thiz) {
    std::unique_lock<std::mutex> lock(g_proxy_mutex);
    if (!g_proxy_running.load()) {
        log_info(LOG_TAG, "jniForceClose: Proxy is not running, skipping force close");
        return 0;
    }

    log_info(LOG_TAG, "jniForceClose: Calling byedpi_stop and shutting down server_fd");
    byedpi_stop();

    int fd = server_fd;
    if (fd >= 0) {
        log_info(LOG_TAG, "jniForceClose: Shutting down server_fd " + std::to_string(fd));
        shutdown(fd, SHUT_RDWR);
    }

    g_proxy_cv.wait_for(lock, std::chrono::milliseconds(2500), []{
        return !g_proxy_running.load();
    });

    if (g_proxy_running.load()) {
        log_warn(LOG_TAG, "jniForceClose: Proxy still marked as running after wait");
    } else {
        log_info(LOG_TAG, "jniForceClose: Proxy thread exited cleanly");
    }
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_example_nozapret_core_HevSocks5Tunnel_TProxyStartService(JNIEnv *env, [[maybe_unused]] jobject thiz, jstring config_path, jint fd) {
    if (!config_path) {
        log_error(LOG_TAG, "TProxyStartService: config_path is null");
        return -1;
    }

    std::unique_lock<std::mutex> lock(g_tunnel_mutex);

    if (g_tunnel_running.load()) {
        log_warn(LOG_TAG, "TProxyStartService: Tunnel currently running, stopping previous instance and waiting...");
        hev_socks5_tunnel_quit();

        bool exited = g_tunnel_cv.wait_for(lock, std::chrono::milliseconds(3000), []{
            return !g_tunnel_running.load();
        });

        if (!exited || g_tunnel_running.load()) {
            log_error(LOG_TAG, "TProxyStartService: Timed out waiting for previous tunnel instance to exit!");
            return -1;
        }
    }

    g_tunnel_running.store(true);

    const char *path = env->GetStringUTFChars(config_path, nullptr);
    if (!path) {
        log_error(LOG_TAG, "TProxyStartService: Failed to get path string");
        g_tunnel_running.store(false);
        g_tunnel_cv.notify_all();
        return -1;
    }

    log_info(LOG_TAG, "TProxyStartService: Starting hev_socks5_tunnel_main");

    lock.unlock();

    int res = -1;
    try {
        res = hev_socks5_tunnel_main(path, fd);
    } catch (...) {
        log_error(LOG_TAG, "TProxyStartService: Fatal error in hev_socks5_tunnel_main");
    }

    env->ReleaseStringUTFChars(config_path, path);

    lock.lock();
    log_info(LOG_TAG, "TProxyStartService: hev_socks5_tunnel_main returned " + std::to_string(res));

    g_tunnel_running.store(false);
    g_tunnel_cv.notify_all();
    return res;
}

JNIEXPORT void JNICALL
Java_com_example_nozapret_core_HevSocks5Tunnel_TProxyStopService([[maybe_unused]] JNIEnv *env, [[maybe_unused]] jobject thiz) {
    log_info(LOG_TAG, "TProxyStopService: Calling hev_socks5_tunnel_quit");
    hev_socks5_tunnel_quit();
}

extern "C" void hev_socks5_tunnel_stats_ex(size_t *tx_packets, size_t *tx_bytes, size_t *rx_packets, size_t *rx_bytes, size_t *active_sessions, int64_t *last_activity_ms);

JNIEXPORT jlongArray JNICALL
Java_com_example_nozapret_core_HevSocks5Tunnel_TProxyGetStats(JNIEnv *env, [[maybe_unused]] jobject thiz) {
    size_t tx_p = 0, tx_b = 0, rx_p = 0, rx_b = 0, active_s = 0;
    int64_t last_act = 0;
    hev_socks5_tunnel_stats_ex(&tx_p, &tx_b, &rx_p, &rx_b, &active_s, &last_act);
    jlongArray result = env->NewLongArray(6);
    jlong stats[6] = {
        static_cast<jlong>(rx_b),
        static_cast<jlong>(tx_b),
        static_cast<jlong>(rx_p),
        static_cast<jlong>(tx_p),
        static_cast<jlong>(active_s),
        static_cast<jlong>(last_act)
    };
    env->SetLongArrayRegion(result, 0, 6, stats);
    return result;
}

} // extern "C"
