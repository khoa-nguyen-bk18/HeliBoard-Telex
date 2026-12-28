# Keeping up with upstream HeliBoard

HeliBoard Telex is HeliBoard ([HeliBorg/HeliBoard](https://github.com/HeliBorg/HeliBoard)) plus a
Vietnamese Telex layer. The layer is kept apart from upstream code so new HeliBoard versions can be
merged with few conflicts:

| Part | Location | Touches upstream files? |
|---|---|---|
| Telex engine, lexicon, slip correction (pure Kotlin/JVM) | `viettelex-core/` | no |
| Glue to HeliBoard: combiner, hooks, settings, settings UI | `app/src/main/java/helium314/keyboard/viettelex/` | no |
| Native ViKey EN/VI auto-switch oracle (C++17/JNI) | `app/src/main/jni/vikey/`, `app/src/main/jni/vikey_autoswitch_jni.cpp` | no |
| UI strings | `res/values*/strings_viettelex.xml` | no |
| One-line hook calls | the files listed below | yes, small |

## Sync workflow

`.github/workflows/sync-upstream.yml` runs only when started by hand (Actions tab → *Sync upstream
HeliBoard* → *Run workflow*, where a release tag such as `v4.4` can be chosen instead of `main`). It runs `scripts/sync-upstream.sh`,
which merges upstream into a copy of `main` and runs the Vietnamese tests. Then:

- **Merged, tests pass**: pushes `upstream-sync/<ref>-<sha>`, builds the debug APK (run artifact) and
  opens a pull request. Install the APK, type a few Vietnamese words, then merge the PR.
- **Merged, Vietnamese tests fail**: the PR is still opened, marked as failing; fix it on that branch.
- **Conflict**: an issue lists the conflicting files; resolve locally as below.

The workflow needs the repository setting *Settings → Actions → General → Allow GitHub Actions to
create and approve pull requests*. Without it, the branch is still pushed and an issue with a
"compare" link is opened instead of the pull request.

## Manual sync / resolving conflicts

```sh
git checkout -b upstream-sync/manual main
scripts/sync-upstream.sh            # or: scripts/sync-upstream.sh v4.4
# on conflict: fix the files, keeping the hook calls listed below
git add -A && git commit --no-edit
./gradlew :viettelex-core:test :app:testDebugUnitTest \
    --tests 'helium314.keyboard.viettelex.*' --tests 'helium314.keyboard.latin.VietTelexInputLogicTest'
```

When resolving, take upstream's version of the code and re-add our hook lines around it. Never move
Vietnamese logic back into upstream files; put it in `VietTelexHooks` instead.

`VietTelexInputLogicTest` types through the real `LatinIME`/`InputLogic`. It fails when an upstream
change makes a hook stop running even if the engine tests still pass, so check it before merging.

## Hook points in upstream files

**`latin/inputlogic/InputLogic.java`**
- `startInput`: `restartCombining(VietTelexHooks.combiningSpecFor(...))` and `VietTelexHooks.resetContext`
- `onCodeInput`: `mConnection.beginBatchEdit()` moved before `VietTelexHooks.beforeCodeInput(...)`,
  which returns `ACTION_UNLEARN_AND_RESET` / `ACTION_RESET` / `ACTION_COMMIT_TYPED` for InputLogic to
  perform (the reset ones handle a letter typed in front of / inside the composing word, e.g. after the
  app emptied the field, before the combiner sees it)
- `handleNonFunctionalEvent`, combining branch: `viet_telex` shares Khipro's auto-space after a picked
  suggestion; DELETE events from a combiner update space state, delete count and shift state
- `handleSeparatorEvent`: `VietTelexHooks.finishBoundary` before committing,
  `VietTelexHooks.noteBoundaryCharacter` after the separator
- `restartSuggestionsAfterDelete`: final `else` calls `VietTelexHooks.reopenAfterDelete`
- `resetEntireInputState`: `VietTelexHooks.resetContext`
- `commitTyped`, `commitCurrentAutoCorrection`: `VietTelexHooks.finishBoundary` (and `VietTelexHooks.resolveBoundaryAutoCorrection` after `performUpdateSuggestionStripSync`)

**`latin/WordComposer.java`**: raw keystroke and touch-event cache (`mVietTelexRawKeystrokes`, `mVietTelexTouchEvents`, copied in the copy
constructor together with `mCombiningSpec`), cursor-at-end notification in
`setCursorPositionWithinWord`, Vietnamese branches in `setBatchInputWord` / `setComposingWord`
(resume the word without replaying it through the combiner), the accessors
`getVietTelexRawKeystrokes`, `getVietTelexTouchEvents`, `hasVietTelexCombiner`, `getVietTelexCombiner`, `syncVietTelexState`, and
`recountCaseFromTypedWord()` (called from `refreshTypedWordCache` and `applyProcessedEvent`: combiner
keys never reach the per-key caps/digit counting, so the case flags HeliBoard uses to capitalize
suggestions and autocorrections are derived from the composed word).

**`latin/suggestions/Suggest.kt`**: `VietTelexHooks.addSuggestions(...)` (with `keyboard` and `mDictionaryFacilitator`) after
`makeFirstTwoSuggestionsNonEmoji`.

**`event/CombinerChain.kt`**: `viet_telex` → `VietTelexCombiner`, `vietTelexCombiner`,
`refreshStateFeedback`.

**`latin/LatinIME.java`**: `VietTelexHooks.onCreate(this)` at the start of `onCreate`.

**`keyboard/MainKeyboardView.java`**: `onDraw` calls `VietTelexHooks.drawDebugOverlay(this, canvas, getKeyboard(), mKeyDetector)`.

**`keyboard/KeyDetector.java`**: `detectHitKey` delegates to `VietTelexHooks.resolveDynamicHitKey(mKeyboard, touchX, touchY, primaryKey)`.

**Vietnamese subtype**: `res/xml/method.xml` (`CombiningRules=viet_telex` on the `vi` subtype),
`latin/utils/SubtypeLocaleUtils.kt` (`vi` defaults to `viet_telex`),
`settings/screens/LanguageScreen.kt` (no missing-dictionary dialog for `vi`).

**Settings UI**: `settings/SettingsContainer.kt` (`createVietnameseSettings`),
`settings/screens/SubtypeScreen.kt` (`VietnameseSubtypeSettings(...)`).

**Suggestions shown in the bar** (fork feature, not Vietnamese-specific; a candidate for its own
upstream PR): `PREF_SUGGESTIONS_IN_STRIP` in `latin/settings/Settings.java`, `Defaults.kt`,
`SettingsValues.java` (`mSuggestionsInStrip`, 3–5); the list entry in
`settings/screens/TextCorrectionScreen.kt`; `updateSuggestionsCountInStrip()` in
`latin/suggestions/SuggestionStripLayoutHelper.java` (count, center slot and weights become non-final);
strings in `res/values*/strings_fork.xml`.

**Fork build/branding** (not Vietnamese logic): `settings.gradle` and `app/build.gradle.kts`
(`:viettelex-core`, arm64 only), `jni/Application.mk`, `jni/Android.mk` (`vikey_autoswitch` module),
`res/values/donottranslate.xml` (app name), `README.md`, `.github/workflows/build-debug-apk.yml`.
