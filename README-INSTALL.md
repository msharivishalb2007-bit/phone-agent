# Phone Agent — Install

1. GitHub repo **Actions** tab → newest green **Build APK** run → download the `phone-agent-apk` artifact, unzip, install `app-debug.apk` (allow install from unknown apps).
2. Open Phone Agent: allow microphone + notifications.
3. Settings → Permissions: turn on **Accessibility** (Installed apps → Phone Agent; if blocked, Apps → Phone Agent → ⋮ → Allow restricted settings) and **Display over other apps**.
4. Settings → Voice and wake: set wake name, enroll your voice (3 samples, quiet place), turn on **Run in background**.
5. Say "Hey <wake name>" and keep speaking your command. Only your enrolled voice works; no beeps, no vibration. Session continues until screen off or "stop".

Everything runs on-device: no cloud, no API key. Brain reasoning is logged in Tasks → Command history; Settings → AI Brain → Brain self-test checks screen analysis.
