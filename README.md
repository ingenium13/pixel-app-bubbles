# QuickBubble — Native Android App Bubbles for Recent Apps (LSPosed API 102)

**QuickBubble** is an all-in-one **modern libxposed API 102 module + instant floating Recent Apps dropdown + Quick Settings Tile + Tasker bridge** built for rooted Android 16/17/18 devices.

Launch it from anywhere (Quick Settings tile, home screen shortcut, gesture app, or Tasker) to see a dropdown of your recently used apps in the **exact Android multitasking/Recents order** (most recent → least recent). Tap any app to immediately open it as a **native Android App Bubble** — replicating Pixel Launcher's App Bubbles from any launcher or screen without knowing which app you want ahead of time.

---

## LSPosed / libxposed API 102 Capabilities

QuickBubble targets **`io.github.libxposed:api:102.0.0`** and **`io.github.libxposed:service:102.0.0`**:

- **Live Hot Reloading (`autoHotReload=true`, `onHotReloading`, `onHotReloaded`, `HookHandle.replaceHook`)**:
  - Updating the QuickBubble APK hot-reloads the SystemUI hook **without rebooting or restarting SystemUI**.
  - On reload, the outgoing generation cleanly unregisters its `BroadcastReceiver` (preventing ClassLoader/DEX leaks) and passes the live `BubbleController`, `IBubblesImpl`, and SystemUI `Context` references via `HotReloadingParam.setSavedInstanceState(...)` to the incoming generation, which atomically replaces hooks by stable hook ID via `HookHandle.replaceHook(...)` and re-registers the receiver immediately.
  - Also exposes a **1-tap "Hot Reload SystemUI Hook"** button inside QuickBubble Settings using `XposedService.hotReloadModule(...)`.
- **Protective Interceptor Hooks (`ExceptionMode.PROTECTIVE`)**:
  - Declared both in `META-INF/xposed/module.prop` and on each `HookBuilder`, guaranteeing hook errors can never crash `com.android.systemui`.
- **Modern `META-INF/xposed/` Metadata (`staticScope=true`)**:
  - Uses `META-INF/xposed/module.prop`, `scope.list` (`com.android.systemui`), and `java_init.list` (`com.quickbubble.xposed.BubbleHookEntry`).
- **RemotePreferences Sync (`getRemotePreferences`)**:
  - Changing the `BubbleController` API strategy in QuickBubble Settings automatically syncs via `XposedService.getRemotePreferences(...)` so external **Tasker broadcasts** immediately honor your preference.
- **Live Target & Framework Telemetry (`XposedService`)**:
  - Displays framework name/version, API version, live `HookedTarget` PID/state (`UP_TO_DATE`, `STALE`, `RELOADING`), hot-reload generation count, and scope status right inside Settings.

---

## Architecture

1. **SystemUI Hook (`com.quickbubble.xposed.BubbleHookEntry : XposedModule`)**:
   - Hooks `com.android.wm.shell.bubbles.BubbleController` constructors & `onInit` (plus `IBubblesImpl` as backup) and registers an exported `BroadcastReceiver` in SystemUI.
   - Uses a **multi-version reflective resolver (`BubbleMethodResolver`)** that automatically binds the best available native App Bubble API on Android 18 (`showAppBubble` with `EntryPoint`/`BubbleBarLocation` → `showOrHideBubble`/`expandStackAndSelectBubble` → task-to-bubble → `showOrHideAppBubble` → `Bubble.createAppBubble` + `inflateAndAdd`) on `BubbleController`'s `mMainExecutor`.
   - Exposes `GET_RECENT_TASKS` directly from SystemUI (`ActivityTaskManager.getRecentTasks`), giving the picker the exact multitasking list in ~3 ms with zero `su` overhead (with automatic root `dumpsys activity recents` fallback).
2. **Instant Floating Dropdown (`PickerActivity`) & Quick Settings Tile (`BubbleTileService`)**:
   - Transparent Material 3 overlay (`excludeFromRecents="true"`, `noHistory="true"`) so it never pollutes your multitasking view.
   - Displays real app icons, labels, and Work Profile / secondary user badges in exact Recents order.
3. **Full Tasker Support**:
   - Ready-to-import Tasker `.tsk.xml` files in [`tasker/`](tasker/).

---

## Setup

### 1. Install & Enable in LSPosed (API 102+)
1. Install the built APK (`app/build/outputs/apk/debug/app-debug.apk`).
2. Open your **LSPosed API 102+ Manager → Modules → QuickBubble** and toggle it **ON** (`com.android.systemui` is declared statically in `META-INF/xposed/scope.list`).
3. **Reboot once** after initial installation so SystemUI loads the module.
   - **Future updates**: Because `autoHotReload=true` is enabled, installing an updated APK hot-reloads directly into running SystemUI with no reboot needed (or tap **Hot Reload SystemUI Hook** in QuickBubble Settings).
4. Open **QuickBubble Settings** (gear icon in LSPosed Manager, long-press app icon → *Settings*, or gear icon inside the picker) and confirm **LSPosed Hook Active**.

### 2. Ways to Launch the Recent Apps Bubble Dropdown
- **Quick Settings Tile (Recommended)**: Swipe down Quick Settings → Edit → drag **Bubble Recent** into your tiles.
- **Home Screen Shortcut / Gesture / Edge Swipe**: Launch **QuickBubble** (or tap **Pin Shortcut** in Settings).
- **Tasker Shortcut**:
  - **Option A (Best UI — native icons, zero root delay)**: Import `tasker/QuickBubble_Picker_Shortcut.tsk.xml` in Tasker (long-press **Tasks** tab → **Import Task**).
  - **Option B (Pure Tasker List Dialog)**: Import `tasker/Bubble_Recent_App_Native_Tasker.tsk.xml` in Tasker.

---

## Broadcast API (Tasker & Shell)

### Bubble any app
- **Action**: `com.quickbubble.action.BUBBLE_APP`
- **Package**: `com.android.systemui`
- **Target**: Broadcast Receiver
- **Extras**:
  - `package` *(String, required unless `component` is set)*: e.g. `com.spotify.music`
  - `component` *(String, optional)*: flattened component, e.g. `com.spotify.music/.MainActivity`
  - `task_id` *(Int, optional)*: task ID from Recents
  - `user_id` *(Int, optional)*: profile/user ID (defaults to current user)
  - `method_override` *(String, optional)*: `auto`, `showAppBubble`, `showOrHideAppBubble`, `createAppBubble`, `task` (defaults to the preference synced via libxposed RemotePreferences)

Example via root shell:
```sh
su -c 'am broadcast -a com.quickbubble.action.BUBBLE_APP -p com.android.systemui --es package com.android.chrome'
```

---

## Author & License

Created by **[ingenium13](https://github.com/ingenium13)**.

Licensed under the [MIT License](LICENSE) — forks and redistributions must retain the copyright and license notice.

