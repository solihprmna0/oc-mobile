cmake_minimum_required(VERSION 3.22.1)
project(ocmp_pty C)

# JNI pseudoterminal bridge for LocalPty (see pty_bridge.c).
# Produces libocmp_pty.so, loaded from Kotlin via System.loadLibrary("ocmp_pty").
# Symbols: Java_ai_opencode_mobilepro_terminal_LocalPty_native*
#   nativeCreate, nativeResize, nativeWrite, nativeRead, nativeClose,
#   nativeIsAlive, nativePid, nativeWait  (instance natives on LocalPty)
add_library(ocmp_pty SHARED pty_bridge.c)

target_compile_options(ocmp_pty PRIVATE
    -Wall
    -Wextra
    -O2
    -fvisibility=hidden
)

# openpty()/forkpty() are declared in <pty.h> at API >= 23 and live in libc
# on Android (no libutil needed); log is pulled in for __android_log_print.
find_library(log-lib log)
target_link_libraries(ocmp_pty ${log-lib})
