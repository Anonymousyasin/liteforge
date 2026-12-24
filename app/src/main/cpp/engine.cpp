#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <deque>
#include <fstream>
#include <map>
#include <memory>
#include <mutex>
#include <random>
#include <set>
#include <string>
#include <thread>
#include <vector>

#include "number_data.h"

#define TAG "FBInfinity"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

namespace {

JavaVM* g_vm = nullptr;
jclass g_bridge = nullptr;

jmethodID g_http = nullptr;
jmethodID g_spawn = nullptr;
jmethodID g_stopLane = nullptr;
jmethodID g_enterCode = nullptr;
jmethodID g_log = nullptr;
jmethodID g_stage = nullptr;
jmethodID g_account = nullptr;
jmethodID g_finished = nullptr;
jmethodID g_saveLane = nullptr;
jmethodID g_phoneModeId = nullptr;
jmethodID g_numberPathId = nullptr;

std::atomic<bool> g_running{false};
std::atomic<int> g_activeWorkers{0};
std::atomic<int> g_created{0};
std::atomic<int> g_confirmed{0};
std::atomic<int> g_failed{0};
std::atomic<int> g_attempts{0};
std::atomic<int> g_laneSeq{0};

int g_workers = 1;
int g_target = 10;
int g_otpSeconds = 240;
std::string g_fixedPassword;
std::atomic<bool> g_phoneMode{false};

struct NumberAllocation {
    std::string number;
    std::string iso;
    std::string country;
    bool retry = false;
};

struct NumberPoolState {
    std::string path;
    std::map<std::string, std::string> uids;
    std::vector<std::string> order;
    std::deque<std::string> pending;
    std::set<std::string> allocated;
};

struct LaneEvent {
    int type;
    std::string data;
};

struct LaneState {
    std::mutex mutex;
    std::condition_variable cv;
    std::deque<LaneEvent> queue;
};

std::mutex g_lanesMutex;
std::map<int, std::shared_ptr<LaneState>> g_lanes;

std::mutex g_codesMutex;
std::set<std::string> g_seenCodes;

std::mutex g_rngMutex;
std::mt19937 g_rng(std::random_device{}());

std::mutex g_numberMutex;
NumberPoolState g_numberPool;

struct Identity {
    std::string first;
    std::string last;
    std::string password;
    std::string twofa;
    std::string gender;
    int day = 1;
    int month = 1;
    int year = 1995;
};

struct Mailbox {
    std::string email;
    std::string password;
    std::set<std::string> checked; // grabmail message ids already read
};

const char* FIRST_F[] = {
        "Amara", "Bella", "Camila", "Dahlia", "Elena", "Freya", "Gia", "Hazel",
        "Iris", "Jade", "Kiara", "Lena", "Maya", "Nina", "Olive", "Priya",
        "Quinn", "Rosa", "Sasha", "Tessa", "Uma", "Vera", "Wren", "Yara",
        "Zoe", "Aisha", "Bianca", "Chloe", "Dana", "Eva", "Fatima", "Gabriela",
        "Hana", "Isabella", "Julia", "Kira", "Lucia", "Mila", "Nadia", "Ola"
};

const char* FIRST_M[] = {
        "Adam", "Ben", "Caleb", "Diego", "Eli", "Felix", "Gabriel", "Hugo",
        "Ivan", "Jonah", "Kai", "Leo", "Marco", "Noah", "Omar", "Pablo",
        "Quentin", "Rafael", "Sam", "Theo", "Umar", "Victor", "Wes", "Xander",
        "Yusuf", "Zane", "Andre", "Bruno", "Carlos", "Daniel", "Emeka", "Finn",
        "George", "Hadi", "Isaac", "Jamal", "Kevin", "Luis", "Mateo", "Niko"
};

const char* LAST[] = {
        "Adams", "Alvarez", "Baker", "Bennett", "Brooks", "Carter", "Chen", "Clarke",
        "Costa", "Davis", "Diaz", "Evans", "Fischer", "Flores", "Foster", "Garcia",
        "Gomez", "Grant", "Green", "Hall", "Harris", "Hayes", "Hernandez", "Hughes",
        "Ito", "Jackson", "James", "Johnson", "Khan", "Kim", "King", "Lee",
        "Lewis", "Lopez", "Martin", "Martinez", "Miller", "Mitchell", "Moore", "Morales",
        "Murphy", "Nakamura", "Nelson", "Nguyen", "Novak", "Ortiz", "Parker", "Patel",
        "Perez", "Phillips", "Powell", "Ramirez", "Reed", "Reyes", "Rivera", "Roberts",
        "Robinson", "Rodriguez", "Ross", "Russell", "Sanchez", "Santos", "Scott", "Silva",
        "Singh", "Smith", "Stewart", "Taylor", "Thomas", "Thompson", "Torres", "Turner",
        "Walker", "Ward", "Watson", "White", "Williams", "Wilson", "Wright", "Young"
};

const char* MONTHS[] = {
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December"
};

struct EnvGuard {
    JNIEnv* env = nullptr;
    bool attached = false;

    EnvGuard() {
        if (g_vm == nullptr) return;
        if (g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_EDETACHED) {
            if (g_vm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
                attached = true;
            } else {
                env = nullptr;
            }
        }
    }

    ~EnvGuard() {
        if (attached && g_vm != nullptr) g_vm->DetachCurrentThread();
    }

    bool ok() const { return env != nullptr; }
};

std::string fromJava(JNIEnv* env, jstring value) {
    if (value == nullptr) return "";
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

jstring toJava(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}

std::string lower(std::string value) {
    std::transform(value.begin(), value.end(), value.begin(),
                   [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    return value;
}

std::string jsonEscape(const std::string& value) {
    std::string out;
    out.reserve(value.size() + 16);
    for (char c : value) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (static_cast<unsigned char>(c) < 0x20) {
                    char buffer[8];
                    std::snprintf(buffer, sizeof(buffer), "\\u%04x", c & 0xff);
                    out += buffer;
                } else {
                    out += c;
                }
        }
    }
    return out;
}

int rnd(int limit) {
    if (limit <= 0) return 0;
    std::lock_guard<std::mutex> lock(g_rngMutex);
    std::uniform_int_distribution<int> dist(0, limit - 1);
    return dist(g_rng);
}


std::string randomPassword(int length) {
    static const char letters[] = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ";
    static const char alnum[] = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    std::string out;
    out.reserve(length);
    for (int i = 0; i < length; i++) {
        out += i == 0 ? letters[rnd(static_cast<int>(sizeof(letters) - 1))]
                      : alnum[rnd(static_cast<int>(sizeof(alnum) - 1))];
    }
    out += static_cast<char>('2' + rnd(8));
    return out;
}

// RFC 4648 base32 secret (20 random bytes -> 32 chars, no padding), same layout fbforge uses.
std::string randomTwofaSecret() {
    static const char b32[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    unsigned char bytes[20];
    {
        std::lock_guard<std::mutex> lock(g_rngMutex);
        for (int i = 0; i < 20; i++) {
            bytes[i] = static_cast<unsigned char>(g_rng() & 0xFF);
        }
    }
    std::string secret;
    secret.reserve(32);
    int buffer = 0;
    int bits = 0;
    for (int i = 0; i < 20; i++) {
        buffer = (buffer << 8) | bytes[i];
        bits += 8;
        while (bits >= 5) {
            secret += b32[(buffer >> (bits - 5)) & 31];
            bits -= 5;
        }
    }
    if (bits > 0) {
        secret += b32[(buffer << (5 - bits)) & 31];
    }
    return secret;
}

Identity makeIdentity() {
    Identity identity;
    bool female = rnd(2) == 0;
    if (female) {
        identity.first = FIRST_F[rnd(static_cast<int>(sizeof(FIRST_F) / sizeof(FIRST_F[0])))];
        identity.gender = "Female";
    } else {
        identity.first = FIRST_M[rnd(static_cast<int>(sizeof(FIRST_M) / sizeof(FIRST_M[0])))];
        identity.gender = "Male";
    }
    identity.last = LAST[rnd(static_cast<int>(sizeof(LAST) / sizeof(LAST[0])))];
    identity.password = randomPassword(14);
    identity.twofa = randomTwofaSecret();
    identity.day = 1 + rnd(28);
    identity.month = 1 + rnd(12);
    identity.year = 1988 + rnd(17);
    return identity;
}

std::string dobString(const Identity& identity) {
    char buffer[16];
    std::snprintf(buffer, sizeof(buffer), "%04d-%02d-%02d",
                  identity.year, identity.month, identity.day);
    return buffer;
}

void sleepInterruptible(int millis) {
    int remaining = millis;
    while (remaining > 0 && g_running.load()) {
        int step = std::min(remaining, 120);
        std::this_thread::sleep_for(std::chrono::milliseconds(step));
        remaining -= step;
    }
}

std::string callHttp(const std::string& method, const std::string& url,
                     const std::string& body, const std::string& bearer) {
    if (g_bridge == nullptr || g_http == nullptr) return "0\nbridge missing";
    EnvGuard guard;
    if (!guard.ok()) return "0\njvm missing";
    JNIEnv* env = guard.env;
    jstring jMethod = toJava(env, method);
    jstring jUrl = toJava(env, url);
    jstring jBody = toJava(env, body);
    jstring jBearer = toJava(env, bearer);
    auto result = static_cast<jstring>(env->CallStaticObjectMethod(
            g_bridge, g_http, jMethod, jUrl, jBody, jBearer));
    std::string out;
    if (result != nullptr) {
        out = fromJava(env, result);
        env->DeleteLocalRef(result);
    }
    env->DeleteLocalRef(jMethod);
    env->DeleteLocalRef(jUrl);
    env->DeleteLocalRef(jBody);
    env->DeleteLocalRef(jBearer);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return "0\njava exception";
    }
    return out;
}

void callIntString(jmethodID method, int lane, const std::string& value) {
    if (g_bridge == nullptr || method == nullptr) return;
    EnvGuard guard;
    if (!guard.ok()) return;
    jstring jValue = toJava(guard.env, value);
    guard.env->CallStaticVoidMethod(g_bridge, method, lane, jValue);
    guard.env->DeleteLocalRef(jValue);
    if (guard.env->ExceptionCheck()) guard.env->ExceptionClear();
}

void callLog(int lane, const std::string& message) {
    LOGI("lane %d · %s", lane, message.c_str());
    callIntString(g_log, lane, message);
}

void callStage(int lane, const std::string& stage) {
    callIntString(g_stage, lane, stage);
}

void callStopLane(int lane) {
    if (g_bridge == nullptr || g_stopLane == nullptr) return;
    EnvGuard guard;
    if (!guard.ok()) return;
    guard.env->CallStaticVoidMethod(g_bridge, g_stopLane, lane);
    if (guard.env->ExceptionCheck()) guard.env->ExceptionClear();
}

void callEnterCode(int lane, const std::string& code) {
    callIntString(g_enterCode, lane, code);
}

void callSpawn(int lane, const Identity& identity, const std::string& email) {
    if (g_bridge == nullptr || g_spawn == nullptr) return;
    EnvGuard guard;
    if (!guard.ok()) return;
    JNIEnv* env = guard.env;
    jstring jFirst = toJava(env, identity.first);
    jstring jLast = toJava(env, identity.last);
    jstring jEmail = toJava(env, email);
    jstring jPassword = toJava(env, identity.password);
    jstring jDay = toJava(env, std::to_string(identity.day));
    jstring jMonth = toJava(env, MONTHS[identity.month - 1]);
    jstring jYear = toJava(env, std::to_string(identity.year));
    jstring jGender = toJava(env, identity.gender);
    env->CallStaticVoidMethod(g_bridge, g_spawn, lane, jFirst, jLast, jEmail,
                              jPassword, jDay, jMonth, jYear, jGender);
    env->DeleteLocalRef(jFirst);
    env->DeleteLocalRef(jLast);
    env->DeleteLocalRef(jEmail);
    env->DeleteLocalRef(jPassword);
    env->DeleteLocalRef(jDay);
    env->DeleteLocalRef(jMonth);
    env->DeleteLocalRef(jYear);
    env->DeleteLocalRef(jGender);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

void callAccount(const std::string& json) {
    if (g_bridge == nullptr || g_account == nullptr) return;
    EnvGuard guard;
    if (!guard.ok()) return;
    jstring jJson = toJava(guard.env, json);
    guard.env->CallStaticVoidMethod(g_bridge, g_account, jJson);
    guard.env->DeleteLocalRef(jJson);
    if (guard.env->ExceptionCheck()) guard.env->ExceptionClear();
}

void callFinished() {
    if (g_bridge == nullptr || g_finished == nullptr) return;
    EnvGuard guard;
    if (!guard.ok()) return;
    guard.env->CallStaticVoidMethod(g_bridge, g_finished);
    if (guard.env->ExceptionCheck()) guard.env->ExceptionClear();
}

void callSaveLane(int lane) {
    if (g_bridge == nullptr || g_saveLane == nullptr) return;
    EnvGuard guard;
    if (!guard.ok()) return;
    guard.env->CallStaticVoidMethod(g_bridge, g_saveLane, lane);
    if (guard.env->ExceptionCheck()) guard.env->ExceptionClear();
}

bool readPhoneModeFromJava() {
    if (g_bridge == nullptr || g_phoneModeId == nullptr) return false;
    EnvGuard guard;
    if (!guard.ok()) return false;
    jboolean value = guard.env->CallStaticBooleanMethod(g_bridge, g_phoneModeId);
    if (guard.env->ExceptionCheck()) {
        guard.env->ExceptionClear();
        return false;
    }
    return value == JNI_TRUE;
}

std::string readNumberStatePathFromJava() {
    if (g_bridge == nullptr || g_numberPathId == nullptr) return "";
    EnvGuard guard;
    if (!guard.ok()) return "";
    auto result = static_cast<jstring>(guard.env->CallStaticObjectMethod(g_bridge, g_numberPathId));
    std::string out;
    if (result != nullptr) {
        out = fromJava(guard.env, result);
        guard.env->DeleteLocalRef(result);
    }
    if (guard.env->ExceptionCheck()) {
        guard.env->ExceptionClear();
        return "";
    }
    return out;
}

std::shared_ptr<LaneState> laneState(int lane) {
    std::lock_guard<std::mutex> lock(g_lanesMutex);
    auto it = g_lanes.find(lane);
    return it == g_lanes.end() ? nullptr : it->second;
}

void registerLane(int lane) {
    auto state = std::make_shared<LaneState>();
    std::lock_guard<std::mutex> lock(g_lanesMutex);
    g_lanes[lane] = state;
}

void unregisterLane(int lane) {
    std::lock_guard<std::mutex> lock(g_lanesMutex);
    g_lanes.erase(lane);
}


int httpStatus(const std::string& response) {
    size_t split = response.find('\n');
    return split == std::string::npos ? 0 : std::atoi(response.substr(0, split).c_str());
}

std::string httpBody(const std::string& response) {
    size_t split = response.find('\n');
    return split == std::string::npos ? "" : response.substr(split + 1);
}

// grabmail publishes three public domains and needs no signup: an address is
// live as soon as mail reaches it. Measured on real Facebook signups with the
// same Chromium flow: grabmail direct 10/10 (mixozia 5, linqmail 4,
// grabmail.io 1) against temp-mail.io 6/10; the per-address @uvorion.com
// alias was refused 0/1. Creation is therefore purely local, and the API is
// only read.
const char* const GRABMAIL_DOMAINS[] = {"mixozia.com", "linqmail.com", "grabmail.io"};
const char* const GRABMAIL_LOGIN_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789";

std::mutex g_grabPaceMutex;
std::chrono::steady_clock::time_point g_grabNext{};

// grabmail allows 60 reads/min per IP and 1/s per address. Serialising every
// read at 1100 ms keeps concurrent lanes under both caps without a 429.
std::string grabmailGet(const std::string& url) {
    std::lock_guard<std::mutex> lock(g_grabPaceMutex);
    auto now = std::chrono::steady_clock::now();
    if (g_grabNext > now) {
        auto wait = std::chrono::duration_cast<std::chrono::milliseconds>(g_grabNext - now).count();
        if (wait > 0) sleepInterruptible(static_cast<int>(wait));
    }
    if (!g_running.load()) return "";
    std::string response = callHttp("GET", url, "", "");
    g_grabNext = std::chrono::steady_clock::now() + std::chrono::milliseconds(1100);
    return response;
}

std::string encodeQuery(const std::string& value) {
    static const char* HEX = "0123456789ABCDEF";
    std::string out;
    out.reserve(value.size() + 8);
    for (unsigned char c : value) {
        if (std::isalnum(c) || c == '-' || c == '_' || c == '.' || c == '~') {
            out += static_cast<char>(c);
        } else {
            out += '%';
            out += HEX[c >> 4];
            out += HEX[c & 15];
        }
    }
    return out;
}

std::vector<std::string> messageIds(const std::string& json) {
    std::vector<std::string> ids;
    const std::string needle = "\"id\":\"";
    size_t pos = 0;
    while ((pos = json.find(needle, pos)) != std::string::npos) {
        size_t start = pos + needle.size();
        size_t end = json.find('"', start);
        if (end == std::string::npos) break;
        ids.push_back(json.substr(start, end - start));
        pos = end + 1;
    }
    return ids;
}

bool createMailbox(Mailbox& mailbox) {
    size_t count = sizeof(GRABMAIL_DOMAINS) / sizeof(GRABMAIL_DOMAINS[0]);
    std::string login;
    login.reserve(12);
    for (int i = 0; i < 12; i++) {
        login += GRABMAIL_LOGIN_CHARS[rnd(static_cast<int>(std::strlen(GRABMAIL_LOGIN_CHARS)))];
    }
    mailbox.email = login + "@" + GRABMAIL_DOMAINS[rnd(static_cast<int>(count))];
    mailbox.password = randomPassword(16);
    mailbox.checked.clear();
    LOGI("mailbox %s via grabmail.io", mailbox.email.c_str());
    return true;
}


std::string jsonUnescape(const std::string& raw) {
    std::string out;
    out.reserve(raw.size());
    for (size_t i = 0; i < raw.size(); ++i) {
        char c = raw[i];
        if (c != '\\' || i + 1 >= raw.size()) {
            out += c;
            continue;
        }
        char n = raw[++i];
        switch (n) {
            case 'n': out += '\n'; break;
            case 'r': out += '\r'; break;
            case 't': out += '\t'; break;
            case 'b': out += '\b'; break;
            case 'f': out += '\f'; break;
            case 'u': {
                if (i + 4 < raw.size()) {
                    unsigned int cp = 0;
                    bool ok = true;
                    for (int k = 1; k <= 4; ++k) {
                        char h = raw[i + k];
                        cp <<= 4;
                        if (h >= '0' && h <= '9') cp |= static_cast<unsigned int>(h - '0');
                        else if (h >= 'a' && h <= 'f') cp |= static_cast<unsigned int>(h - 'a' + 10);
                        else if (h >= 'A' && h <= 'F') cp |= static_cast<unsigned int>(h - 'A' + 10);
                        else { ok = false; break; }
                    }
                    if (ok) {
                        i += 4;
                        if (cp < 0x80) {
                            out += static_cast<char>(cp);
                        } else if (cp < 0x800) {
                            out += static_cast<char>(0xC0 | (cp >> 6));
                            out += static_cast<char>(0x80 | (cp & 0x3F));
                        } else {
                            out += static_cast<char>(0xE0 | (cp >> 12));
                            out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
                            out += static_cast<char>(0x80 | (cp & 0x3F));
                        }
                        break;
                    }
                }
                break;
            }
            default: out += n; break;
        }
    }
    return out;
}

// ---- generated phone number pool ------------------------------------------

std::string generateNationalRange(const std::string& pattern, size_t begin, size_t end) {
    std::vector<std::pair<size_t, size_t>> branches;
    int depth = 0;
    size_t start = begin;
    for (size_t i = begin; i < end; ++i) {
        char c = pattern[i];
        if (c == '(') {
            depth++;
        } else if (c == ')') {
            depth--;
        } else if (c == '|' && depth == 0) {
            branches.push_back({start, i});
            start = i + 1;
        }
    }
    branches.push_back({start, end});
    auto chosen = branches[rnd(static_cast<int>(branches.size()))];
    std::string out;
    size_t branchEnd = chosen.second;
    size_t i = chosen.first;
    while (i < branchEnd) {
        char c = pattern[i];
        if (c == '(') {
            int nested = 1;
            size_t j = i + 1;
            while (j < branchEnd) {
                if (pattern[j] == '(') {
                    nested++;
                } else if (pattern[j] == ')') {
                    nested--;
                    if (nested == 0) break;
                }
                j++;
            }
            out += generateNationalRange(pattern, i + 1, j);
            i = j + 1;
        } else if (c == '.') {
            out += static_cast<char>('0' + rnd(10));
            i++;
        } else if (c == '[') {
            size_t close = pattern.find(']', i);
            if (close == std::string::npos || close >= branchEnd) close = branchEnd;
            std::vector<char> choices;
            size_t k = i + 1;
            while (k < close) {
                if (k + 2 < close && pattern[k + 1] == '-') {
                    for (char d = pattern[k]; d <= pattern[k + 2]; ++d) choices.push_back(d);
                    k += 3;
                } else {
                    choices.push_back(pattern[k]);
                    k++;
                }
            }
            if (!choices.empty()) out += choices[rnd(static_cast<int>(choices.size()))];
            i = close + 1;
        } else {
            out += c;
            i++;
        }
    }
    return out;
}

std::string generateCountryNumber(const NumberCountry& country) {
    std::string pattern(country.pattern == nullptr ? "" : country.pattern);
    return std::string("+") + country.dial + generateNationalRange(pattern, 0, pattern.size());
}

bool jsonStringField(const std::string& line, const char* key, std::string* out) {
    std::string needle = std::string("\"") + key + "\":\"";
    size_t pos = line.find(needle);
    if (pos == std::string::npos) return false;
    size_t i = pos + needle.size();
    std::string raw;
    while (i < line.size()) {
        char c = line[i];
        if (c == '\\' && i + 1 < line.size()) {
            raw += c;
            raw += line[++i];
            i++;
            continue;
        }
        if (c == '"') break;
        raw += c;
        i++;
    }
    *out = jsonUnescape(raw);
    return true;
}

void loadNumberPool(const std::string& path) {
    std::lock_guard<std::mutex> lock(g_numberMutex);
    g_numberPool = NumberPoolState();
    g_numberPool.path = path;
    if (path.empty()) return;
    std::ifstream in(path);
    if (!in) return;
    std::string line;
    std::set<std::string> seen;
    while (std::getline(in, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line.empty()) continue;
        std::string number;
        if (!jsonStringField(line, "number", &number) || number.empty()) continue;
        std::string uid;
        jsonStringField(line, "uid", &uid);
        if (seen.insert(number).second) g_numberPool.order.push_back(number);
        g_numberPool.uids[number] = uid;
    }
    for (const std::string& number : g_numberPool.order) {
        auto it = g_numberPool.uids.find(number);
        if (it != g_numberPool.uids.end() && it->second.empty()) {
            g_numberPool.pending.push_back(number);
        }
    }
}

void numberCounts(int& done, int& pending) {
    std::lock_guard<std::mutex> lock(g_numberMutex);
    done = 0;
    pending = 0;
    for (const auto& entry : g_numberPool.uids) {
        if (entry.second.empty()) pending++;
        else done++;
    }
}

bool allocateNumber(NumberAllocation& out) {
    std::lock_guard<std::mutex> lock(g_numberMutex);
    while (!g_numberPool.pending.empty()) {
        std::string number = g_numberPool.pending.front();
        g_numberPool.pending.pop_front();
        auto it = g_numberPool.uids.find(number);
        if (it == g_numberPool.uids.end() || !it->second.empty()) continue;
        if (!g_numberPool.allocated.insert(number).second) continue;
        out = NumberAllocation();
        out.number = number;
        out.retry = true;
        return true;
    }
    for (int attempt = 0; attempt < 4096; ++attempt) {
        const NumberCountry& country = NUMBER_COUNTRIES[rnd(NUMBER_COUNTRY_COUNT)];
        std::string number = generateCountryNumber(country);
        if (g_numberPool.uids.find(number) != g_numberPool.uids.end()) continue;
        if (!g_numberPool.allocated.insert(number).second) continue;
        g_numberPool.uids[number] = "";
        out = NumberAllocation();
        out.number = number;
        out.iso = country.iso;
        out.country = country.name;
        out.retry = false;
        return true;
    }
    return false;
}

void recordNumber(const std::string& number, const std::string& uid,
                  const std::string& password, const std::string& status) {
    if (number.empty()) return;
    std::lock_guard<std::mutex> lock(g_numberMutex);
    g_numberPool.uids[number] = uid;
    if (g_numberPool.path.empty()) return;
    std::string line = "{\"number\":\"" + jsonEscape(number)
            + "\",\"uid\":\"" + jsonEscape(uid)
            + "\",\"pass\":\"" + jsonEscape(password)
            + "\",\"status\":\"" + jsonEscape(status)
            + "\",\"ts\":" + std::to_string(static_cast<long long>(std::time(nullptr))) + "}\n";
    std::ofstream out(g_numberPool.path, std::ios::app);
    if (out) {
        out << line;
        out.flush();
    }
}

std::string htmlToText(const std::string& html) {
    std::string lowerHtml = lower(html);
    std::string out;
    out.reserve(html.size());
    size_t i = 0;
    while (i < html.size()) {
        if (lowerHtml.compare(i, 6, "<style") == 0 || lowerHtml.compare(i, 7, "<script") == 0) {
            bool isStyle = lowerHtml.compare(i, 6, "<style") == 0;
            std::string closeTag = isStyle ? "</style" : "</script";
            size_t end = lowerHtml.find(closeTag, i);
            if (end == std::string::npos) break;
            i = end + closeTag.size();
            while (i < html.size() && html[i] != '>') i++;
            if (i < html.size()) i++;
            out += ' ';
            continue;
        }
        if (html[i] == '<') {
            size_t end = html.find('>', i);
            if (end == std::string::npos) break;
            i = end + 1;
            out += ' ';
            continue;
        }
        out += html[i++];
    }
    return out;
}

std::string stripUrls(std::string text) {
    size_t pos = 0;
    while ((pos = text.find("http", pos)) != std::string::npos) {
        size_t end = pos;
        while (end < text.size()) {
            unsigned char ch = static_cast<unsigned char>(text[end]);
            if (std::isspace(ch) || text[end] == '"' || text[end] == '<' || text[end] == ')' ||
                text[end] == '>') {
                break;
            }
            end++;
        }
        text.erase(pos, end - pos);
    }
    return text;
}

// Accepts contiguous 5-8 digits or spaced/hyphen-grouped ones ("123 456", "123-456").
std::string digitsCodeInWindow(const std::string& text, size_t from, size_t to) {
    size_t limit = std::min(to, text.size());
    size_t i = from;
    while (i < limit) {
        if (!std::isdigit(static_cast<unsigned char>(text[i]))) {
            i++;
            continue;
        }
        std::string digits;
        size_t lastDigit = i;
        size_t j = i;
        while (j < limit) {
            char c = text[j];
            if (std::isdigit(static_cast<unsigned char>(c))) {
                if (digits.size() >= 9) break;
                digits += c;
                lastDigit = j;
                j++;
            } else if ((c == ' ' || c == '-' || c == '\t') && j + 1 < limit &&
                       std::isdigit(static_cast<unsigned char>(text[j + 1])) &&
                       digits.size() < 8) {
                j++;
            } else {
                break;
            }
        }
        if (digits.size() >= 5 && digits.size() <= 8) {
            if (digits.size() == 8 &&
                ((digits.compare(0, 2, "19") == 0) || (digits.compare(0, 2, "20") == 0))) {
                i = lastDigit + 1;
                continue;
            }
            return digits;
        }
        i = lastDigit + 1;
    }
    return "";
}

std::string codeFromText(const std::string& rawText) {
    std::string text = stripUrls(rawText);
    std::string lowText = lower(text);
    static const char* keys[] = {"code", "confirmation", "confirm", "verify",
                                 "verification", "security", "enter", "otp"};
    for (const char* key : keys) {
        size_t keyLen = std::strlen(key);
        size_t pos = 0;
        while ((pos = lowText.find(key, pos)) != std::string::npos) {
            size_t from = pos > 60 ? pos - 60 : 0;
            size_t to = std::min(text.size(), pos + keyLen + 180);
            std::string found = digitsCodeInWindow(text, from, to);
            if (!found.empty()) return found;
            pos += keyLen;
        }
    }
    return digitsCodeInWindow(text, 0, text.size());
}





// Pulls every JSON string value out of a provider payload and hunts a code in
// the text, so a provider renaming its fields never breaks OTP extraction.
std::string extractCodeLoose(const std::string& raw) {
    std::string text;
    size_t i = 0;
    while (i < raw.size()) {
        if (raw[i] != '"') {
            text += raw[i++];
            continue;
        }
        std::string value;
        for (i++; i < raw.size(); ++i) {
            char c = raw[i];
            if (c == '\\' && i + 1 < raw.size()) {
                value += c;
                value += raw[++i];
                continue;
            }
            if (c == '"') {
                i++;
                break;
            }
            value += c;
        }
        text += jsonUnescape(value);
        text += '\n';
    }
    std::string code = codeFromText(text);
    if (!code.empty()) return code;
    return codeFromText(htmlToText(jsonUnescape(raw)));
}


std::string pollCode(Mailbox& mailbox, int timeoutSeconds) {
    auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(timeoutSeconds);
    std::string encoded = encodeQuery(mailbox.email);
    int waitMs = 900;
    while (g_running.load() && std::chrono::steady_clock::now() < deadline) {
        std::string list = grabmailGet(
                "https://grabmail.io/api/v1/mailbox?address=" + encoded);
        if (httpStatus(list) == 200) {
            for (const std::string& id : messageIds(httpBody(list))) {
                if (mailbox.checked.count(id) != 0) continue;
                std::string detail = grabmailGet(
                        "https://grabmail.io/api/v1/message/" + encodeQuery(id)
                        + "?mailbox=" + encoded);
                if (httpStatus(detail) != 200) continue;
                mailbox.checked.insert(id);
                std::string code = extractCodeLoose(httpBody(detail));
                if (code.empty()) continue;
                bool fresh = false;
                {
                    std::lock_guard<std::mutex> lock(g_codesMutex);
                    fresh = g_seenCodes.insert(code).second;
                }
                if (fresh) {
                    LOGI("otp %s via grabmail.io", code.c_str());
                    return code;
                }
            }
        }
        sleepInterruptible(waitMs);
        if (waitMs < 1100) waitMs += 50;
    }
    return "";
}
bool waitEvent(int lane, const std::vector<int>& wanted, int timeoutMillis,
               int* outType, std::string* outData) {
    auto state = laneState(lane);
    if (state == nullptr) return false;
    auto deadline = std::chrono::steady_clock::now()
            + std::chrono::milliseconds(timeoutMillis);
    while (g_running.load() && std::chrono::steady_clock::now() < deadline) {
        std::unique_lock<std::mutex> lock(state->mutex);
        if (state->queue.empty()) {
            state->cv.wait_for(lock, std::chrono::milliseconds(250));
        }
        while (!state->queue.empty()) {
            LaneEvent event = state->queue.front();
            state->queue.pop_front();
            if (event.type == 7) {
                *outType = event.type;
                *outData = event.data;
                return true;
            }
            for (int type : wanted) {
                if (event.type == type) {
                    *outType = event.type;
                    *outData = event.data;
                    return true;
                }
            }
        }
    }
    return false;
}

void failLane(int lane, const std::string& reason) {
    g_failed.fetch_add(1);
    callLog(lane, "failed · " + reason);
    callStage(lane, "failed");
    callStopLane(lane);
}

void recordAccount(int lane, const Identity& identity,
                   const std::string& login, const std::string& mailPassword,
                   const std::string& mailProvider, const std::string& number,
                   const std::string& uid, const std::string& status,
                   const std::string& cookies) {
    g_created.fetch_add(1);
    if (status == "confirmed") g_confirmed.fetch_add(1);

    std::string json = "{";
    json += "\"email\":\"" + jsonEscape(login) + "\",";
    json += "\"password\":\"" + jsonEscape(identity.password) + "\",";
    json += "\"mailPassword\":\"" + jsonEscape(mailPassword) + "\",";
    json += "\"mailProvider\":\"" + jsonEscape(mailProvider) + "\",";
    if (!number.empty()) {
        json += "\"number\":\"" + jsonEscape(number) + "\",";
    }
    json += "\"twofa\":\"" + jsonEscape(identity.twofa) + "\",";
    json += "\"uid\":\"" + jsonEscape(uid) + "\",";
    json += "\"status\":\"" + jsonEscape(status) + "\",";
    json += "\"cookies\":\"" + jsonEscape(cookies) + "\",";
    json += "\"name\":\"" + jsonEscape(identity.first + " " + identity.last) + "\",";
    json += "\"dob\":\"" + dobString(identity) + "\",";
    json += "\"sex\":\"" + jsonEscape(identity.gender) + "\",";
    json += "\"lane\":" + std::to_string(lane) + ",";
    json += "\"ts\":" + std::to_string(static_cast<long long>(std::time(nullptr)));
    json += "}";
    callAccount(json);
    callLog(lane, "account " + status + " · " + login + " · uid " + uid);
    callStage(lane, status);
    if (!number.empty()) {
        recordNumber(number, uid, identity.password, status);
    }
}

void workerLoop(int index) {
    while (g_running.load()) {
        if (g_created.load() >= g_target) break;
        if (g_attempts.load() >= g_target * 10 + 10) break;

        Identity identity = makeIdentity();
        if (!g_fixedPassword.empty()) identity.password = g_fixedPassword;
        g_attempts.fetch_add(1);
        int lane = g_laneSeq.fetch_add(1) + 1;
        registerLane(lane);

        callLog(lane, "identity " + identity.first + " " + identity.last
                + " · " + dobString(identity) + " · " + identity.gender);

        bool phoneMode = g_phoneMode.load();
        NumberAllocation allocated;
        bool hasNumber = false;
        if (phoneMode) {
            if (!allocateNumber(allocated)) {
                failLane(lane, "number pool exhausted");
                unregisterLane(lane);
                continue;
            }
            hasNumber = true;
            if (allocated.retry) {
                callLog(lane, "number " + allocated.number + " · retry pending from state");
            } else {
                callLog(lane, "number " + allocated.number + " · "
                        + allocated.country + " (" + allocated.iso + ")");
            }
        } else {
            callStage(lane, "mailbox");
        }

        Mailbox mailbox;
        int type = 0;
        std::string data;
        bool got = false;
        bool mailGaveUp = false;
        bool phoneConfirm = false;

        for (int spawnTry = 1; spawnTry <= 3 && g_running.load() && !got; spawnTry++) {
            if (spawnTry > 1) {
                auto st = laneState(lane);
                if (st != nullptr) {
                    std::lock_guard<std::mutex> lock(st->mutex);
                    st->queue.clear();
                }
                callLog(lane, "fresh webview · try " + std::to_string(spawnTry));
            }

            std::string identifier;
            if (hasNumber) {
                identifier = allocated.number;
            } else {
                // Fresh inbox per try: a rejected signup is usually the email
                // domain, so reusing the same inbox just repeats the rejection.
                bool mailOk = false;
                for (int mailTry = 0; mailTry < 5 && g_running.load() && !mailOk; mailTry++) {
                    mailOk = createMailbox(mailbox);
                    if (!mailOk && g_running.load()) {
                        callLog(lane, "mailbox busy · retrying");
                        sleepInterruptible(700 + mailTry * 500 + rnd(400));
                    }
                }
                if (!mailOk) {
                    failLane(lane, "mailbox create failed");
                    mailGaveUp = true;
                    break;
                }
                callLog(lane, "inbox " + mailbox.email + " · grabmail.io ready");
                identifier = mailbox.email;
            }

            callStage(lane, spawnTry == 1 ? "opening" : "reopening");
            callSpawn(lane, identity, identifier);
            type = 0;
            data.clear();
            got = waitEvent(lane, {3, 4}, 210000, &type, &data);
            if (got && type == 7) got = false;
            if (phoneMode && got && type == 3) {
                // Generated numbers cannot receive an OTP; a confirmation page
                // means the session did not land.
                phoneConfirm = true;
                break;
            }
            if (!got && g_running.load()) {
                callStopLane(lane);
                sleepInterruptible(500);
            }
        }
        if (mailGaveUp) {
            unregisterLane(lane);
            continue;
        }
        if (phoneConfirm) {
            // In phone mode, reaching the confirmation page means the session
            // landed (phone numbers cannot receive OTP). Record the account
            // if we have a uid, otherwise mark the number as failed for retry.
            // Do not fall through to the regular hasNumber handling below.
            size_t split = data.find('|');
            std::string uid = split == std::string::npos ? data : data.substr(0, split);
            if (!uid.empty() && hasNumber) {
                recordAccount(lane, identity, allocated.number, "", "phone",
                              allocated.number, uid, "created",
                              split == std::string::npos ? "" : data.substr(split + 1));
            } else if (hasNumber) {
                recordNumber(allocated.number, "", identity.password, "failed");
            }
            // Landed on confirmation page in phone mode — account is created,
            // lane completes successfully (no OTP needed for phone numbers).
            callStopLane(lane);
            unregisterLane(lane);
            sleepInterruptible(350);
            continue;
        }
        if (!got) {
            if (g_running.load()) failLane(lane, "lane timed out");
            if (hasNumber) recordNumber(allocated.number, "", identity.password, "failed");
            callStopLane(lane);
            unregisterLane(lane);
            continue;
        }

        if (hasNumber) {
            size_t split = data.find('|');
            std::string uid = split == std::string::npos ? data : data.substr(0, split);
            std::string cookies = split == std::string::npos ? "" : data.substr(split + 1);
            if (uid.empty()) {
                recordNumber(allocated.number, "", identity.password, "failed");
                failLane(lane, "no uid");
            } else {
                recordAccount(lane, identity, allocated.number, "", "phone",
                              allocated.number, uid, "created", cookies);
            }
            callStopLane(lane);
            unregisterLane(lane);
            sleepInterruptible(350);
            continue;
        }

        std::string uid;
        std::string cookies;
        std::string status;

        if (type == 4) {
            size_t split = data.find('|');
            uid = split == std::string::npos ? data : data.substr(0, split);
            cookies = split == std::string::npos ? "" : data.substr(split + 1);
            status = "created";
        } else {
            callStage(lane, "otp wait");
            callLog(lane, "confirmation page · polling mailbox");
            std::string code = pollCode(mailbox, g_otpSeconds);
            if (code.empty()) {
                callLog(lane, "no otp · saving session as unconfirmed");
                callSaveLane(lane);
                int saveType = 0;
                std::string saveData;
                if (waitEvent(lane, {5, 6}, 20000, &saveType, &saveData)) {
                    if (saveType != 5 && saveType != 6) {
                        callLog(lane, "save aborted · " + saveData);
                    } else {
                        size_t split = saveData.find('|');
                        std::string suid = split == std::string::npos ? saveData : saveData.substr(0, split);
                        std::string scookies = split == std::string::npos ? "" : saveData.substr(split + 1);
                        if (!suid.empty()) {
                            recordAccount(lane, identity, mailbox.email, mailbox.password,
                                          "grabmail.io", "", suid, "unconfirmed", scookies);
                        }
                    }
                }
                callStopLane(lane);
                unregisterLane(lane);
                continue;
            }
            callLog(lane, "otp " + code + " · submitting");
            callStage(lane, "code entered");
            callEnterCode(lane, code);

            int confirmType = 0;
            std::string confirmData;
            bool confirmed = waitEvent(lane, {5, 6}, 130000, &confirmType, &confirmData);
            if (!confirmed) {
                if (g_running.load()) failLane(lane, "confirmation timed out");
                callStopLane(lane);
                unregisterLane(lane);
                continue;
            }
            size_t split = confirmData.find('|');
            uid = split == std::string::npos ? confirmData : confirmData.substr(0, split);
            cookies = split == std::string::npos ? "" : confirmData.substr(split + 1);
            status = confirmType == 5 ? "confirmed" : "unconfirmed";
        }

        recordAccount(lane, identity, mailbox.email, mailbox.password, "grabmail.io",
                      "", uid, status, cookies);
        callStopLane(lane);
        unregisterLane(lane);
        sleepInterruptible(350);
    }

    int remaining = g_activeWorkers.fetch_sub(1) - 1;
    if (remaining == 0) {
        g_running.store(false);
        callFinished();
    }
}

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    (void) reserved;
    g_vm = vm;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    jclass bridge = env->FindClass("com/veqxoo/liteforge/EngineBridge");
    if (bridge == nullptr) {
        env->ExceptionClear();
        LOGI("EngineBridge not found");
        return JNI_VERSION_1_6;
    }
    g_bridge = static_cast<jclass>(env->NewGlobalRef(bridge));
    env->DeleteLocalRef(bridge);
    if (g_bridge == nullptr) return JNI_VERSION_1_6;

    g_http = env->GetStaticMethodID(g_bridge, "http",
            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    g_spawn = env->GetStaticMethodID(g_bridge, "spawnLane",
            "(ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
            "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    g_stopLane = env->GetStaticMethodID(g_bridge, "stopLane", "(I)V");
    g_enterCode = env->GetStaticMethodID(g_bridge, "enterCode", "(ILjava/lang/String;)V");
    g_log = env->GetStaticMethodID(g_bridge, "log", "(ILjava/lang/String;)V");
    g_stage = env->GetStaticMethodID(g_bridge, "stage", "(ILjava/lang/String;)V");
    g_account = env->GetStaticMethodID(g_bridge, "account", "(Ljava/lang/String;)V");
    g_finished = env->GetStaticMethodID(g_bridge, "finished", "()V");
    g_saveLane = env->GetStaticMethodID(g_bridge, "saveLane", "(I)V");
    g_phoneModeId = env->GetStaticMethodID(g_bridge, "phoneMode", "()Z");
    g_numberPathId = env->GetStaticMethodID(g_bridge, "numberStatePath", "()Ljava/lang/String;");
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        LOGI("bridge method lookup failed");
    }
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_veqxoo_liteforge_NativeEngine_start(JNIEnv* env, jclass clazz,
                                             jint workers, jint target, jint otpSeconds,
                                             jstring fixedPassword) {
    (void) clazz;
    if (g_activeWorkers.load() > 0) return -1;
    g_fixedPassword = fixedPassword == nullptr ? "" : fromJava(env, fixedPassword);

    bool phoneMode = readPhoneModeFromJava();
    g_phoneMode.store(phoneMode);
    std::string statePath = phoneMode ? readNumberStatePathFromJava() : "";
    loadNumberPool(statePath);
    if (phoneMode) {
        int done = 0;
        int pending = 0;
        numberCounts(done, pending);
        callLog(0, "number pool · " + std::to_string(NUMBER_COUNTRY_COUNT)
                + " world formats · " + std::to_string(done) + " landed · "
                + std::to_string(pending) + " pending retry · "
                + (statePath.empty() ? "memory" : statePath));
    }

    g_workers = std::max(1, std::min(16, static_cast<int>(workers)));
    g_workers = std::min(g_workers, std::max(1, static_cast<int>(target)));
    g_target = std::max(1, std::min(9999999, static_cast<int>(target)));
    g_otpSeconds = std::max(30, std::min(900, static_cast<int>(otpSeconds)));

    g_created.store(0);
    g_confirmed.store(0);
    g_failed.store(0);
    g_attempts.store(0);
    g_laneSeq.store(0);
    {
        std::lock_guard<std::mutex> lock(g_codesMutex);
        g_seenCodes.clear();
    }
    g_activeWorkers.store(g_workers);
    g_running.store(true);

    for (int i = 0; i < g_workers; i++) {
        try {
            std::thread([i]() { workerLoop(i); }).detach();
        } catch (...) {
            g_activeWorkers.fetch_sub(1);
            if (g_activeWorkers.load() == 0) {
                g_running.store(false);
                callFinished();
            }
        }
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_veqxoo_liteforge_NativeEngine_stop(JNIEnv* env, jclass clazz) {
    (void) env;
    (void) clazz;
    g_running.store(false);
    std::lock_guard<std::mutex> lock(g_lanesMutex);
    for (auto& entry : g_lanes) {
        if (entry.second != nullptr) entry.second->cv.notify_all();
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_veqxoo_liteforge_NativeEngine_stats(JNIEnv* env, jclass clazz) {
    (void) clazz;
    std::string json = "{";
    json += "\"running\":" + std::to_string(g_running.load() ? 1 : 0) + ",";
    json += "\"active\":" + std::to_string(g_activeWorkers.load()) + ",";
    json += "\"created\":" + std::to_string(g_created.load()) + ",";
    json += "\"confirmed\":" + std::to_string(g_confirmed.load()) + ",";
    json += "\"failed\":" + std::to_string(g_failed.load()) + ",";
    json += "\"attempts\":" + std::to_string(g_attempts.load()) + ",";
    json += "\"workers\":" + std::to_string(g_workers) + ",";
    json += "\"target\":" + std::to_string(g_target) + ",";
    int numberDone = 0;
    int numberPending = 0;
    numberCounts(numberDone, numberPending);
    json += "\"phoneMode\":" + std::to_string(g_phoneMode.load() ? 1 : 0) + ",";
    json += "\"numberCountries\":" + std::to_string(NUMBER_COUNTRY_COUNT) + ",";
    json += "\"numberDone\":" + std::to_string(numberDone) + ",";
    json += "\"numberPending\":" + std::to_string(numberPending);
    json += "}";
    return toJava(env, json);
}

extern "C" JNIEXPORT void JNICALL
Java_com_veqxoo_liteforge_NativeEngine_laneEvent(JNIEnv* env, jclass clazz,
                                                 jint lane, jint type, jstring data) {
    (void) clazz;
    std::string value = fromJava(env, data);
    auto state = laneState(lane);
    if (state == nullptr) return;
    {
        std::lock_guard<std::mutex> lock(state->mutex);
        state->queue.push_back({static_cast<int>(type), value});
    }
    state->cv.notify_all();
}

extern "C" JNIEXPORT void JNICALL
Java_com_veqxoo_liteforge_NativeEngine_shutdown(JNIEnv* env, jclass clazz) {
    (void) env;
    (void) clazz;
    g_running.store(false);
    std::lock_guard<std::mutex> lock(g_lanesMutex);
    for (auto& entry : g_lanes) {
        if (entry.second != nullptr) entry.second->cv.notify_all();
    }
}
