cmake_minimum_required(VERSION 3.22.1)
project("native_sink")

add_library(native_sink SHARED native_sink.cpp)

# decent-usb-audio-driver (MIT, see THIRD_PARTY_NOTICES.md): UAC2 exclusive
# USB output via usbdevfs isochronous transfers.
add_library(decent_usb_audio SHARED usb-audio-output.cpp)

find_library(aaudio-lib aaudio)
find_library(log-lib log)

target_link_libraries(native_sink ${aaudio-lib} ${log-lib})
target_link_libraries(decent_usb_audio ${log-lib})
