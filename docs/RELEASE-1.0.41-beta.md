# 星瑞管家 1.0.41-beta

- Improve the vehicle dashboard and foreground steering-wheel capture using the target head unit's Android 9 CarService path. Steering input remains passive and only runs in the open guide.
- Let users preview a video wallpaper and reload the selected file when changing an already active wallpaper.
- Report ADB settings, adbd, and USB state separately so the app does not claim a PC connection it cannot verify.
- During full diagnostics, guide the user to open the dash-camera app and view a clip, then collect bounded connection evidence without reading the recording.
- Keep vehicle permissions that require a platform/vendor grant out of Android runtime permission prompts.
- Exclude the local-only vehicle development knowledgebase from both Git and the corresponding-source archive.
