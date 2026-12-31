# AI Camera Pro

Android camera app prototype targeting modern Android phones, including vivo iQOO 13 / OriginOS.

## Version 0.2.0
- CameraX live preview and front/rear switching
- Tap-to-focus / metering
- Exposure compensation control (device-supported range)
- Digital zoom control (device-supported range)
- Flash toggle when a flash unit is available
- Rule-of-thirds composition grid
- 3s / 10s shutter timer
- On-device ML Kit image labeling for basic scene/object labels
- Save photos to Pictures/AI Camera Pro

## Build
GitHub Actions runs on pushes to `main` and via manual workflow dispatch. Download the `AI-Camera-Pro-debug` artifact from the completed run.

## Important limitations
ML Kit image labeling is generic image/subject labeling, not a dedicated photography-scene classifier. CameraX exposure, zoom, and flash capabilities depend on the active camera hardware. HDR, Night, Portrait and manufacturer-specific image processing are not yet integrated; availability must be validated on the target device.
