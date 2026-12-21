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
#include <map>
#include <memory>
#include <mutex>
#include <random>
#include <set>
#include <string>
#include <thread>
#include <vector>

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
    std::string token;    // bearer/API token for the provider, when it has one
    std::string session;  // extra provider secret (guerrilla sid, etc.)
    std::string provider; // human-readable provider id, logged and saved with the account
    std::set<std::string> checked; // message ids already parsed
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

std::string jsonValue(const std::string& json, const std::string& key) {
    std::string needle = "\"" + key + "\":\"";
    size_t start = json.find(needle);
    if (start == std::string::npos) return "";
    start += needle.size();
    size_t end = json.find('"', start);
    if (end == std::string::npos) return "";
    return json.substr(start, end - start);
}

int rnd(int limit) {
    if (limit <= 0) return 0;
    std::lock_guard<std::mutex> lock(g_rngMutex);
    std::uniform_int_distribution<int> dist(0, limit - 1);
    return dist(g_rng);
}

std::string randomLogin(int length) {
    static const char chars[] = "abcdefghijkmnpqrstuvwxyz23456789";
    std::string out;
    out.reserve(length);
    for (int i = 0; i < length; i++) out += chars[rnd(static_cast<int>(sizeof(chars) - 1))];
    return out;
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

std::vector<std::string> domainsFrom(const std::string& body) {
    std::vector<std::string> out;
    std::string needle = "\"domain\":\"";
    size_t pos = 0;
    while ((pos = body.find(needle, pos)) != std::string::npos) {
        pos += needle.size();
        size_t end = body.find('"', pos);
        if (end == std::string::npos) break;
        std::string domain = body.substr(pos, end - pos);
        // Only this domain's own object: a look-ahead window leaks the next
        // entry's flags into the decision.
        size_t objectStart = body.rfind('{', pos);
        size_t objectEnd = body.find('}', end);
        std::string context = lower(body.substr(
                objectStart == std::string::npos ? 0 : objectStart,
                (objectEnd == std::string::npos ? body.size() : objectEnd)
                        - (objectStart == std::string::npos ? 0 : objectStart)));
        if (!domain.empty()
                && context.find("\"isprivate\":true") == std::string::npos
                && context.find("\"isactive\":false") == std::string::npos) {
            out.push_back(domain);
        }
        pos = end;
    }
    return out;
}

std::mutex g_mailGateMutex;
std::condition_variable g_mailGateCv;
int g_mailActive = 0;
const int MAIL_PARALLEL = 4;

// Caps concurrent mailbox creations so lanes actually overlap without
// tripping mail.tm's per-IP rate limit into a storm.
struct MailSlot {
    bool ok = false;

    MailSlot() {
        std::unique_lock<std::mutex> lock(g_mailGateMutex);
        while (g_mailActive >= MAIL_PARALLEL) {
            if (!g_running.load()) return;
            g_mailGateCv.wait_for(lock, std::chrono::milliseconds(250));
        }
        g_mailActive++;
        ok = true;
    }

    ~MailSlot() {
        if (!ok) return;
        {
            std::lock_guard<std::mutex> lock(g_mailGateMutex);
            g_mailActive--;
        }
        g_mailGateCv.notify_one();
    }
};

long long nowMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();
}

int httpStatus(const std::string& response) {
    size_t split = response.find('\n');
    return split == std::string::npos ? 0 : std::atoi(response.substr(0, split).c_str());
}

std::string httpBody(const std::string& response) {
    size_t split = response.find('\n');
    return split == std::string::npos ? "" : response.substr(split + 1);
}

std::mutex g_mailCooldownMutex;
long long g_mailtmCooldownUntil = 0;
long long g_mailgwCooldownUntil = 0;
int g_mailProviderSeq = 0;

// mail.tm / mail.gw share the Zeon API. A host that reports no public domains
// (mail.tm regularly purges them) or rate-limits us is skipped for a while so
// lanes fall through to the next provider instead of stalling on it.
bool createZeonMailbox(Mailbox& mailbox, const std::string& host, long long& cooldownUntil) {
    {
        std::lock_guard<std::mutex> lock(g_mailCooldownMutex);
        if (nowMs() < cooldownUntil) return false;
    }
    std::string response = callHttp("GET", "https://" + host + "/domains", "", "");
    int status = httpStatus(response);
    if (status != 200) {
        LOGI("%s domains -> %d (cooling)", host.c_str(), status);
        std::lock_guard<std::mutex> lock(g_mailCooldownMutex);
        cooldownUntil = nowMs() + (status == 429 ? 60000 : 20000);
        return false;
    }
    std::vector<std::string> domains = domainsFrom(httpBody(response));
    if (domains.empty()) {
        LOGI("%s no public domains (cooling)", host.c_str());
        std::lock_guard<std::mutex> lock(g_mailCooldownMutex);
        cooldownUntil = nowMs() + 120000;
        return false;
    }
    size_t tries = std::min<size_t>(domains.size(), 3);
    for (size_t i = 0; i < tries && g_running.load(); i++) {
        const std::string& domain = domains[(i + static_cast<size_t>(rnd(1000))) % domains.size()];
        mailbox.email = randomLogin(12) + "@" + domain;
        mailbox.password = randomPassword(16);
        std::string payload = "{\"address\":\"" + mailbox.email
                + "\",\"password\":\"" + mailbox.password + "\"}";
        std::string created = callHttp("POST", "https://" + host + "/accounts", payload, "");
        int code = httpStatus(created);
        if (code == 429) {
            LOGI("%s account -> 429 (cooling)", host.c_str());
            std::lock_guard<std::mutex> lock(g_mailCooldownMutex);
            cooldownUntil = nowMs() + 90000;
            return false;
        }
        if (code != 200 && code != 201) {
            LOGI("%s account -> %d", host.c_str(), code);
            sleepInterruptible(300 + rnd(250));
            continue;
        }
        std::string tokenResponse = callHttp("POST", "https://" + host + "/token", payload, "");
        int tokenCode = httpStatus(tokenResponse);
        if (tokenCode == 429) {
            LOGI("%s token -> 429 (cooling)", host.c_str());
            std::lock_guard<std::mutex> lock(g_mailCooldownMutex);
            cooldownUntil = nowMs() + 90000;
            return false;
        }
        if (tokenCode != 200) {
            LOGI("%s token -> %d", host.c_str(), tokenCode);
            continue;
        }
        mailbox.token = jsonValue(httpBody(tokenResponse), "token");
        if (!mailbox.token.empty()) {
            mailbox.provider = host == "api.mail.tm" ? "mail.tm" : "mail.gw";
            return true;
        }
    }
    return false;
}

// api.internal.temp-mail.io hands out an anonymous inbox plus its token.
bool createTempMailIo(Mailbox& mailbox) {
    std::string created = callHttp("POST",
            "https://api.internal.temp-mail.io/api/v3/email/new",
            "{\"min_name_length\":10,\"max_name_length\":10}", "");
    int code = httpStatus(created);
    if (code != 200 && code != 201) {
        LOGI("temp-mail.io create -> %d", code);
        return false;
    }
    std::string body = httpBody(created);
    mailbox.email = jsonValue(body, "email");
    mailbox.token = jsonValue(body, "token");
    mailbox.password = randomPassword(16);
    mailbox.provider = "temp-mail.io";
    return !mailbox.email.empty();
}

// web2.temp-mail.org hands out an anonymous inbox plus a JWT; Cloudflare lets
// the app's Chrome user agent through, so no extra headers are needed.
bool createTempMailOrg(Mailbox& mailbox) {
    std::string created = callHttp("POST", "https://web2.temp-mail.org/mailbox", "", "");
    int code = httpStatus(created);
    if (code != 200 && code != 201) {
        LOGI("temp-mail.org create -> %d", code);
        return false;
    }
    std::string body = httpBody(created);
    mailbox.email = jsonValue(body, "mailbox");
    mailbox.token = jsonValue(body, "token");
    mailbox.password = randomPassword(16);
    mailbox.provider = "temp-mail.org";
    return !mailbox.email.empty() && !mailbox.token.empty();
}

// maildrop.cc needs no setup at all: any local part is already a live inbox.
// One probe request keeps a dead service from burning a whole lane.
bool createMaildrop(Mailbox& mailbox) {
    mailbox.email = randomLogin(12) + "@maildrop.cc";
    mailbox.password = randomPassword(16);
    mailbox.provider = "maildrop.cc";
    std::string alias = mailbox.email.substr(0, mailbox.email.find('@'));
    std::string query = "{\"query\":\"query { inbox(mailbox:\\\"" + alias + "\\\") { id } }\"}";
    std::string probe = callHttp("POST", "https://api.maildrop.cc/graphql", query, "");
    if (httpStatus(probe) != 200) {
        LOGI("maildrop.cc probe -> %d", httpStatus(probe));
        return false;
    }
    return true;
}

// Guerrilla Mail hands out a session address + sid token in one call.
bool createGuerrilla(Mailbox& mailbox) {
    std::string response = callHttp("GET",
            "https://api.guerrillamail.com/ajax.php?f=get_email_address&lang=en&site=guerrillamail.com",
            "", "");
    if (httpStatus(response) != 200) {
        LOGI("guerrillamail create -> %d", httpStatus(response));
        return false;
    }
    std::string body = httpBody(response);
    mailbox.email = jsonValue(body, "email_addr");
    mailbox.session = jsonValue(body, "sid_token");
    mailbox.password = randomPassword(16);
    mailbox.provider = "guerrillamail";
    return !mailbox.email.empty() && !mailbox.session.empty();
}

// tempmail.plus: any address works, guarded by a PIN that reads also need.
bool createTempMailPlus(Mailbox& mailbox) {
    mailbox.email = randomLogin(12) + "@rover.info";
    mailbox.session = std::to_string(1000 + rnd(9000));
    mailbox.password = randomPassword(16);
    mailbox.provider = "tempmail.plus";
    std::string probe = callHttp("GET", "https://tempmail.plus/api/mails?email="
            + mailbox.email + "&epin=" + mailbox.session, "", "");
    if (httpStatus(probe) != 200) {
        LOGI("tempmail.plus probe -> %d", httpStatus(probe));
        return false;
    }
    return true;
}

// inboxkitten: a catch-all worker, no creation call at all.
bool createInboxKitten(Mailbox& mailbox) {
    mailbox.email = randomLogin(12) + "@inboxkitten.com";
    mailbox.password = randomPassword(16);
    mailbox.provider = "inboxkitten";
    std::string recipient = mailbox.email.substr(0, mailbox.email.find('@'));
    std::string probe = callHttp("GET",
            "https://inboxkitten.com/api/v1/mail/list?recipient=" + recipient, "", "");
    if (httpStatus(probe) != 200) {
        LOGI("inboxkitten probe -> %d", httpStatus(probe));
        return false;
    }
    return true;
}

bool createMailbox(Mailbox& mailbox) {
    MailSlot slot;
    if (!slot.ok) return false;
    int start = 0;
    {
        std::lock_guard<std::mutex> lock(g_mailCooldownMutex);
        start = g_mailProviderSeq++;
    }
    for (int round = 0; round < 3 && g_running.load(); round++) {
        for (int i = 0; i < 8 && g_running.load(); i++) {
            int which = (start + i) % 8;
            bool created = false;
            switch (which) {
                case 0: created = createZeonMailbox(mailbox, "api.mail.tm", g_mailtmCooldownUntil); break;
                case 1: created = createTempMailIo(mailbox); break;
                case 2: created = createTempMailOrg(mailbox); break;
                case 3: created = createMaildrop(mailbox); break;
                case 4: created = createGuerrilla(mailbox); break;
                case 5: created = createTempMailPlus(mailbox); break;
                case 6: created = createInboxKitten(mailbox); break;
                default: created = createZeonMailbox(mailbox, "api.mail.gw", g_mailgwCooldownUntil); break;
            }
            if (created) {
                LOGI("mailbox %s via %s", mailbox.email.c_str(), mailbox.provider.c_str());
                sleepInterruptible(150 + rnd(150));
                return true;
            }
            mailbox.token.clear();
            mailbox.session.clear();
        }
        sleepInterruptible(1200 + round * 700 + rnd(500));
    }
    return false;
}

std::vector<std::string> messageIds(const std::string& body) {
    std::vector<std::string> ids;
    size_t pos = 0;
    while ((pos = body.find("\"id\"", pos)) != std::string::npos) {
        size_t i = pos + 4;
        while (i < body.size() && (body[i] == ' ' || body[i] == '\t' || body[i] == '\n')) i++;
        if (i >= body.size() || body[i] != ':') { pos = i; continue; }
        i++;
        while (i < body.size() && (body[i] == ' ' || body[i] == '\t' || body[i] == '\n')) i++;
        if (i >= body.size() || body[i] != '"') { pos = i; continue; }
        i++;
        size_t start = i;
        while (i < body.size() && std::isxdigit(static_cast<unsigned char>(body[i]))) i++;
        if (i - start == 24 && i < body.size() && body[i] == '"') {
            ids.push_back(body.substr(start, 24));
        }
        pos = i;
    }
    return ids;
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

std::string jsonStringField(const std::string& json, const std::string& key) {
    std::string needle = "\"" + key + "\":\"";
    size_t start = json.find(needle);
    if (start == std::string::npos) {
        needle = "\"" + key + "\": \"";
        start = json.find(needle);
        if (start == std::string::npos) return "";
    }
    start += needle.size();
    std::string raw;
    for (size_t i = start; i < json.size(); ++i) {
        char c = json[i];
        if (c == '\\' && i + 1 < json.size()) {
            raw += c;
            raw += json[++i];
            continue;
        }
        if (c == '"') break;
        raw += c;
    }
    return jsonUnescape(raw);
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

std::string extractCode(const std::string& raw) {
    std::string plain = jsonStringField(raw, "text");
    std::string subject = jsonStringField(raw, "subject");
    std::string intro = jsonStringField(raw, "intro");
    std::string combined = plain + "\n" + subject + "\n" + intro;
    if (!combined.empty()) {
        std::string code = codeFromText(combined);
        if (!code.empty()) return code;
    }
    std::string htmlText = jsonUnescape(jsonStringField(raw, "html"));
    if (htmlText.empty()) {
        std::string marker = "\"html\":[";
        size_t start = raw.find(marker);
        if (start != std::string::npos) {
            htmlText = jsonUnescape(raw.substr(start + marker.size()));
        }
    }
    std::string stripped = htmlToText(htmlText);
    if (stripped.empty()) stripped = htmlToText(jsonUnescape(raw));
    return codeFromText(stripped);
}

std::vector<std::string> jsonStringValues(const std::string& json, const std::string& key,
                                          size_t max) {
    std::vector<std::string> out;
    std::string needle = "\"" + key + "\":\"";
    size_t pos = 0;
    while (out.size() < max && (pos = json.find(needle, pos)) != std::string::npos) {
        pos += needle.size();
        std::string raw;
        for (size_t i = pos; i < json.size(); ++i) {
            char c = json[i];
            if (c == '\\' && i + 1 < json.size()) {
                raw += c;
                raw += json[++i];
                continue;
            }
            if (c == '"') {
                pos = i + 1;
                break;
            }
            raw += c;
        }
        out.push_back(jsonUnescape(raw));
    }
    return out;
}

std::vector<long long> numericValues(const std::string& json, const std::string& key,
                                    size_t max) {
    std::vector<long long> out;
    std::string needle = "\"" + key + "\":";
    size_t pos = 0;
    while (out.size() < max && (pos = json.find(needle, pos)) != std::string::npos) {
        pos += needle.size();
        while (pos < json.size() && (json[pos] == ' ' || json[pos] == '\t')) pos++;
        size_t start = pos;
        while (pos < json.size() && std::isdigit(static_cast<unsigned char>(json[pos]))) pos++;
        if (pos > start) out.push_back(std::atoll(json.substr(start, pos - start).c_str()));
    }
    return out;
}

std::string mimeBody(const std::string& raw) {
    size_t split = raw.find("\r\n\r\n");
    if (split != std::string::npos) return raw.substr(split + 4);
    split = raw.find("\n\n");
    return split == std::string::npos ? raw : raw.substr(split + 2);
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

std::string fetchZeonCode(Mailbox& mailbox, const std::string& host) {
    std::string response = callHttp("GET", "https://" + host + "/messages?page=1",
                                    "", mailbox.token);
    if (httpStatus(response) != 200) return "";
    std::string body = httpBody(response);
    for (const std::string& id : messageIds(body)) {
        if (mailbox.checked.count(id)) continue;
        std::string message = callHttp("GET", "https://" + host + "/messages/" + id,
                                       "", mailbox.token);
        if (httpStatus(message) != 200) continue;
        mailbox.checked.insert(id);
        std::string code = extractCode(httpBody(message));
        if (!code.empty()) return code;
    }
    return "";
}

std::string fetchTempMailIoCode(Mailbox& mailbox) {
    std::string response = callHttp("GET",
            "https://api.internal.temp-mail.io/api/v3/email/" + mailbox.email + "/messages",
            "", "");
    if (httpStatus(response) != 200) return "";
    return extractCodeLoose(httpBody(response));
}

std::string fetchTempMailOrgCode(Mailbox& mailbox) {
    std::string response = callHttp("GET", "https://web2.temp-mail.org/messages",
                                    "", mailbox.token);
    if (httpStatus(response) != 200) return "";
    return extractCodeLoose(httpBody(response));
}

std::string fetchMaildropCode(Mailbox& mailbox) {
    std::string alias = mailbox.email.substr(0, mailbox.email.find('@'));
    std::string query = "{\"query\":\"query { inbox(mailbox:\\\"" + alias
            + "\\\") { id subject headerfrom data html } }\"}";
    std::string response = callHttp("POST", "https://api.maildrop.cc/graphql", query, "");
    if (httpStatus(response) != 200) return "";
    std::string body = httpBody(response);
    std::string code = codeFromText(jsonStringField(body, "subject"));
    if (!code.empty()) return code;
    for (const std::string& data : jsonStringValues(body, "data", 8)) {
        code = codeFromText(htmlToText(mimeBody(data)));
        if (!code.empty()) return code;
    }
    for (const std::string& html : jsonStringValues(body, "html", 8)) {
        code = codeFromText(htmlToText(html));
        if (!code.empty()) return code;
    }
    return "";
}

std::string fetchGuerrillaCode(Mailbox& mailbox) {
    std::string list = callHttp("GET",
            "https://api.guerrillamail.com/ajax.php?f=check_email&seq=0&sid_token="
                    + mailbox.session, "", "");
    if (httpStatus(list) != 200) return "";
    std::string body = httpBody(list);
    std::string code = codeFromText(jsonStringField(body, "mail_subject"));
    if (!code.empty()) return code;
    for (long long id : numericValues(body, "mail_id", 6)) {
        std::string key = std::to_string(id);
        if (mailbox.checked.count(key)) continue;
        std::string mail = callHttp("GET",
                "https://api.guerrillamail.com/ajax.php?f=fetch_email&email_id=" + key
                        + "&sid_token=" + mailbox.session, "", "");
        if (httpStatus(mail) != 200) continue;
        mailbox.checked.insert(key);
        std::string mailBody = httpBody(mail);
        code = codeFromText(jsonStringField(mailBody, "mail_subject") + "\n"
                            + jsonStringField(mailBody, "mail_body"));
        if (!code.empty()) return code;
    }
    return "";
}

std::string fetchTempMailPlusCode(Mailbox& mailbox) {
    std::string inbox = "https://tempmail.plus/api/mails?email=" + mailbox.email
            + "&epin=" + mailbox.session;
    std::string response = callHttp("GET", inbox, "", "");
    if (httpStatus(response) != 200) return "";
    std::string body = httpBody(response);
    std::string code = codeFromText(jsonStringField(body, "mail_subject"));
    if (!code.empty()) return code;
    for (const std::string& excerpt : jsonStringValues(body, "mail_excerpt", 5)) {
        code = codeFromText(excerpt);
        if (!code.empty()) return code;
    }
    for (long long id : numericValues(body, "mail_id", 5)) {
        std::string key = std::to_string(id);
        if (mailbox.checked.count(key)) continue;
        std::string mail = callHttp("GET",
                "https://tempmail.plus/api/mails/" + key + "?email=" + mailbox.email
                        + "&epin=" + mailbox.session, "", "");
        if (httpStatus(mail) != 200) continue;
        mailbox.checked.insert(key);
        code = extractCodeLoose(httpBody(mail));
        if (!code.empty()) return code;
    }
    return "";
}

std::string fetchInboxKittenCode(Mailbox& mailbox) {
    std::string recipient = mailbox.email.substr(0, mailbox.email.find('@'));
    std::string response = callHttp("GET",
            "https://inboxkitten.com/api/v1/mail/list?recipient=" + recipient, "", "");
    if (httpStatus(response) != 200) return "";
    return extractCodeLoose(httpBody(response));
}

std::string pollCode(Mailbox& mailbox, int timeoutSeconds) {
    auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(timeoutSeconds);
    int waitMs = 250;
    while (g_running.load() && std::chrono::steady_clock::now() < deadline) {
        std::string code;
        if (mailbox.provider == "mail.tm") code = fetchZeonCode(mailbox, "api.mail.tm");
        else if (mailbox.provider == "mail.gw") code = fetchZeonCode(mailbox, "api.mail.gw");
        else if (mailbox.provider == "temp-mail.io") code = fetchTempMailIoCode(mailbox);
        else if (mailbox.provider == "temp-mail.org") code = fetchTempMailOrgCode(mailbox);
        else if (mailbox.provider == "maildrop.cc") code = fetchMaildropCode(mailbox);
        else if (mailbox.provider == "guerrillamail") code = fetchGuerrillaCode(mailbox);
        else if (mailbox.provider == "tempmail.plus") code = fetchTempMailPlusCode(mailbox);
        else if (mailbox.provider == "inboxkitten") code = fetchInboxKittenCode(mailbox);
        if (!code.empty()) {
            bool fresh = false;
            {
                std::lock_guard<std::mutex> lock(g_codesMutex);
                fresh = g_seenCodes.insert(code).second;
            }
            if (fresh) {
                LOGI("otp %s via %s", code.c_str(), mailbox.provider.c_str());
                return code;
            }
        }
        sleepInterruptible(waitMs);
        if (waitMs < 700) waitMs += 150;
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

void recordAccount(int lane, const Identity& identity, const Mailbox& mailbox,
                   const std::string& uid, const std::string& status,
                   const std::string& cookies) {
    g_created.fetch_add(1);
    if (status == "confirmed") g_confirmed.fetch_add(1);

    std::string json = "{";
    json += "\"email\":\"" + jsonEscape(mailbox.email) + "\",";
    json += "\"password\":\"" + jsonEscape(identity.password) + "\",";
    json += "\"mailPassword\":\"" + jsonEscape(mailbox.password) + "\",";
    json += "\"mailProvider\":\"" + jsonEscape(mailbox.provider) + "\",";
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
    callLog(lane, "account " + status + " · " + mailbox.email + " · uid " + uid);
    callStage(lane, status);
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

        callStage(lane, "mailbox");
        callLog(lane, "identity " + identity.first + " " + identity.last
                + " · " + dobString(identity) + " · " + identity.gender);

        Mailbox mailbox;
        int type = 0;
        std::string data;
        bool got = false;
        bool mailGaveUp = false;

        for (int spawnTry = 1; spawnTry <= 3 && g_running.load() && !got; spawnTry++) {
            if (spawnTry > 1) {
                auto st = laneState(lane);
                if (st != nullptr) {
                    std::lock_guard<std::mutex> lock(st->mutex);
                    st->queue.clear();
                }
                callLog(lane, "fresh webview · try " + std::to_string(spawnTry));
            }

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
            callLog(lane, "inbox " + mailbox.email + " · " + mailbox.provider + " ready");

            callStage(lane, spawnTry == 1 ? "opening" : "reopening");
            callSpawn(lane, identity, mailbox.email);
            type = 0;
            data.clear();
            got = waitEvent(lane, {3, 4}, 210000, &type, &data);
            if (got && type == 7) got = false;
            if (!got && g_running.load()) {
                callStopLane(lane);
                sleepInterruptible(500);
            }
        }
        if (mailGaveUp) {
            unregisterLane(lane);
            continue;
        }
        if (!got) {
            if (g_running.load()) failLane(lane, "lane timed out");
            callStopLane(lane);
            unregisterLane(lane);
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
                            recordAccount(lane, identity, mailbox, suid, "unconfirmed", scookies);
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

        recordAccount(lane, identity, mailbox, uid, status, cookies);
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
    json += "\"target\":" + std::to_string(g_target);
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
