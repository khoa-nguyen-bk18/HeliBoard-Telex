// SPDX-License-Identifier: GPL-3.0-only
// JNI bridge to ViKey's Engine/Driver for HeliBoard-Telex auto-switch oracle.
#include <jni.h>
#include <string>
#include "Driver.h"

int vLanguage = 1, vSwitchKeyStatus = 0, vCheckSpelling = 1, vUseModernOrthography = 1,
    vRestoreIfWrongSpelling = 1, vFixRecommendBrowser = 1, vUseSmartSwitchKey = 0,
    vOtherLanguage = 0, vAutoSwitchByTyping = 1;

static bool keyFor(jchar c, Uint16& key, bool& shift) {
    static const Uint16 letters[26] = {
        KEY_A, KEY_B, KEY_C, KEY_D, KEY_E, KEY_F, KEY_G, KEY_H, KEY_I, KEY_J, KEY_K, KEY_L, KEY_M,
        KEY_N, KEY_O, KEY_P, KEY_Q, KEY_R, KEY_S, KEY_T, KEY_U, KEY_V, KEY_W, KEY_X, KEY_Y, KEY_Z
    };
    static const Uint16 digits[10] = {
        KEY_0, KEY_1, KEY_2, KEY_3, KEY_4, KEY_5, KEY_6, KEY_7, KEY_8, KEY_9
    };
    shift = false;
    if (c >= 'a' && c <= 'z') { key = letters[c - 'a']; return true; }
    if (c >= 'A' && c <= 'Z') { key = letters[c - 'A']; shift = true; return true; }
    if (c >= '0' && c <= '9') { key = digits[c - '0']; return true; }
    switch (c) {
        case ' ': key = KEY_SPACE; return true;
        case '\n': key = KEY_RETURN; return true;
        case '\t': key = KEY_TAB; return true;
        case ',': key = KEY_COMMA; return true;
        case '.': key = KEY_DOT; return true;
        case ';': key = KEY_SEMICOLON; return true;
        case ':': key = KEY_SEMICOLON; shift = true; return true;
        case '?': key = KEY_SLASH; shift = true; return true;
        case '/': key = KEY_SLASH; return true;
        case '!': key = KEY_1; shift = true; return true;
        case '\'': key = KEY_QUOTE; return true;
        case '"': key = KEY_QUOTE; shift = true; return true;
        case '(': key = KEY_9; shift = true; return true;
        case ')': key = KEY_0; shift = true; return true;
        case '[': key = KEY_LEFT_BRACKET; return true;
        case ']': key = KEY_RIGHT_BRACKET; return true;
        case '-': key = KEY_MINUS; return true;
    }
    return false;
}

static VikeyDriver* D(jlong h) { return reinterpret_cast<VikeyDriver*>(h); }

// Pack VKEdit into a Java String: char[0] = deleteCount, char[1] = flags (bit 0: languageChanged), char[2..] = text.
static jstring packEdit(JNIEnv* env, const VKEdit& e) {
    std::u16string s;
    s.reserve(2 + e.text.size());
    s.push_back(static_cast<char16_t>(e.deleteCount));
    s.push_back(static_cast<char16_t>(e.languageChanged ? 1 : 0));
    s += e.text;
    return env->NewString(reinterpret_cast<const jchar*>(s.data()), static_cast<jsize>(s.size()));
}

extern "C" {

JNIEXPORT jlong JNICALL Java_helium314_keyboard_viettelex_VikeyAutoSwitchNative_create(JNIEnv*, jclass) {
    auto* d = new VikeyDriver();
    d->pauseAfterManual = 5.0;
    return reinterpret_cast<jlong>(d);
}

JNIEXPORT void JNICALL Java_helium314_keyboard_viettelex_VikeyAutoSwitchNative_destroy(JNIEnv*, jclass, jlong h) {
    delete D(h);
}

JNIEXPORT jint JNICALL Java_helium314_keyboard_viettelex_VikeyAutoSwitchNative_language(JNIEnv*, jclass, jlong) {
    return vLanguage;
}

JNIEXPORT void JNICALL Java_helium314_keyboard_viettelex_VikeyAutoSwitchNative_setLanguage(JNIEnv*, jclass, jlong h, jint lang) {
    D(h)->setLanguage(lang);
}

JNIEXPORT void JNICALL Java_helium314_keyboard_viettelex_VikeyAutoSwitchNative_configure(
    JNIEnv*, jclass, jlong h, jboolean autoSwitch, jdouble pauseSec, jint telexStyle, jboolean modernOrthography
) {
    D(h)->autoSwitch = autoSwitch;
    D(h)->pauseAfterManual = pauseSec;
    vTelexStyle = telexStyle < 0 ? 0 : (telexStyle > 2 ? 2 : telexStyle);
    vUseModernOrthography = modernOrthography ? 1 : 0;
    vCheckSpelling = 1;
    vSetCheckSpelling();
    vRestoreIfWrongSpelling = 1;
}

JNIEXPORT jstring JNICALL Java_helium314_keyboard_viettelex_VikeyAutoSwitchNative_typeChar(
    JNIEnv* env, jclass, jlong h, jchar c, jdouble nowSec
) {
    Uint16 key;
    bool shift;
    if (!keyFor(c, key, shift)) {
        D(h)->resetContext();
        VKEdit e;
        e.text.push_back(static_cast<char16_t>(c));
        return packEdit(env, e);
    }
    return packEdit(env, D(h)->press(key, shift, nowSec));
}

JNIEXPORT jstring JNICALL Java_helium314_keyboard_viettelex_VikeyAutoSwitchNative_backspace(
    JNIEnv* env, jclass, jlong h, jdouble nowSec
) {
    return packEdit(env, D(h)->press(KEY_DELETE, false, nowSec));
}

JNIEXPORT void JNICALL Java_helium314_keyboard_viettelex_VikeyAutoSwitchNative_manualSwitch(
    JNIEnv*, jclass, jlong h, jdouble nowSec
) {
    D(h)->manualSwitch(nowSec);
}

JNIEXPORT void JNICALL Java_helium314_keyboard_viettelex_VikeyAutoSwitchNative_resetContext(JNIEnv*, jclass, jlong h) {
    D(h)->resetContext();
}

}
