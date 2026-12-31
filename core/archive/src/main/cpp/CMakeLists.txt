# RAR reading: the unmodified UnRAR library (unrar/, see unrar/license.txt) and its JNI bridge.
# The source list is the "lib" target of unrar/makefile; RAR_SMP is left out so every callback
# runs on the calling thread.
cmake_minimum_required(VERSION 3.22)
project(aetherrar CXX)

set(UNRAR_SOURCES
    rar strlist strfn pathfn smallfn global file filefn filcreat
    archive arcread unicode system crypt crc rawread encname
    resource match timefn rdwrfn consio options errhnd rarvm secpassword
    rijndael getbits sha1 sha256 blake2s hash extinfo extract volume
    list find unpack headers threadpool rs16 cmddata ui largepage
    filestr scantree dll qopen)
list(TRANSFORM UNRAR_SOURCES PREPEND unrar/)
list(TRANSFORM UNRAR_SOURCES APPEND .cpp)

add_library(aetherrar SHARED rar_jni.cpp ${UNRAR_SOURCES})
target_include_directories(aetherrar PRIVATE unrar)
target_compile_features(aetherrar PRIVATE cxx_std_17)
target_compile_definitions(aetherrar PRIVATE RARDLL _FILE_OFFSET_BITS=64 _LARGEFILE_SOURCE)
target_compile_options(aetherrar PRIVATE
    -O2 -fexceptions -frtti -fvisibility=hidden
    -Wno-logical-op-parentheses -Wno-switch -Wno-dangling-else -Wno-unused-parameter)
target_link_options(aetherrar PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
