@echo off
"C:\\Users\\r.kolomeichuk.ao\\Documents\\GitHub\\Android\\cmake\\3.22.1\\bin\\cmake.exe" ^
  "-HC:\\Users\\r.kolomeichuk.ao\\Documents\\GitHub\\test\\app\\src\\main\\cpp" ^
  "-DCMAKE_SYSTEM_NAME=Android" ^
  "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON" ^
  "-DCMAKE_SYSTEM_VERSION=29" ^
  "-DANDROID_PLATFORM=android-29" ^
  "-DANDROID_ABI=x86_64" ^
  "-DCMAKE_ANDROID_ARCH_ABI=x86_64" ^
  "-DANDROID_NDK=C:\\Users\\r.kolomeichuk.ao\\Documents\\GitHub\\Android\\ndk\\27.2.12479018" ^
  "-DCMAKE_ANDROID_NDK=C:\\Users\\r.kolomeichuk.ao\\Documents\\GitHub\\Android\\ndk\\27.2.12479018" ^
  "-DCMAKE_TOOLCHAIN_FILE=C:\\Users\\r.kolomeichuk.ao\\Documents\\GitHub\\Android\\ndk\\27.2.12479018\\build\\cmake\\android.toolchain.cmake" ^
  "-DCMAKE_MAKE_PROGRAM=C:\\Users\\r.kolomeichuk.ao\\Documents\\GitHub\\Android\\cmake\\3.22.1\\bin\\ninja.exe" ^
  "-DCMAKE_LIBRARY_OUTPUT_DIRECTORY=C:\\Users\\r.kolomeichuk.ao\\Documents\\GitHub\\test\\app\\build\\intermediates\\cxx\\Debug\\5b4h5ji4\\obj\\x86_64" ^
  "-DCMAKE_RUNTIME_OUTPUT_DIRECTORY=C:\\Users\\r.kolomeichuk.ao\\Documents\\GitHub\\test\\app\\build\\intermediates\\cxx\\Debug\\5b4h5ji4\\obj\\x86_64" ^
  "-DCMAKE_BUILD_TYPE=Debug" ^
  "-BC:\\Users\\r.kolomeichuk.ao\\Documents\\GitHub\\test\\app\\.cxx\\Debug\\5b4h5ji4\\x86_64" ^
  -GNinja
