# Third-party notices

## decent-player — decent-usb-audio-driver (MIT)

USB Audio Class 2.0 exclusive-output driver used for the USB exclusive
output mode, from https://github.com/Ma145/decent-player (v0.1.0),
Copyright (c) 2026 Marcelo Silva, MIT License (full text in
THIRD_PARTY_LICENSE_decent-player.txt).

Vendored files:
- app/src/main/java/com/decent/usbaudio/ (UsbAudioDevice, UsbAudioStream,
  UsbAudioDeviceInfo, UsbAudioException)
- app/src/main/cpp/usb-audio-output.cpp / .h

Only the MIT-licensed library components are used. The AGPL-3.0 test
harness (driver/Felicity) is NOT included.

Local modifications to the vendored driver:
- UsbAudioDevice.parseBestAltSetting: Format Type I descriptor offsets
  corrected to the UAC1 layout (bSubslotSize at [5], bBitResolution at
  [6]); upstream read [4]/[5] (channel count / subslot size), which
  produced a bogus bit depth on 16-bit devices.
- UsbAudioDevice: added setSampleRateUac1 / readSampleRateUac1
  (endpoint-addressed SET_CUR/GET_CUR sampling-frequency control) for
  UAC1 devices, which have no clock-source entity.
- usb-audio-output.cpp/.h + UsbAudioStream: full-speed (UAC1) packet
  sizing. Feedback payloads are parsed by length (3 bytes = Q10.14
  frames per 1ms frame, 4 bytes = Q16.16 frames per microframe), a
  full-speed hint can be set from Kotlin for UAC1 devices, and a
  nativeGetDiag JNI reports the transfer state for diagnostics.
