#!/usr/bin/env python3
"""Build the pinned CHD encoder as an Android-packaged PIE executable."""
from pathlib import Path
import os, shutil, subprocess, sys
root=Path(__file__).resolve().parents[1]
output=Path(sys.argv[1]).resolve()
sdk=Path(sys.argv[2]) if len(sys.argv)>2 and sys.argv[2] else None
source=root/'third_party/chdman'
if not (source/'src/tools/chdman.cpp').is_file():
    subprocess.run(['git','submodule','update','--init','--depth','1','--','third_party/chdman'],cwd=root,check=True)
generated=root/'build/chd-source'
subprocess.run([sys.executable,str(root/'scripts/prepare-chdman.py'),str(generated)],check=True)
build=root/'build/chd-build'
command=['cmake','-S',str(generated),'-B',str(build),'-G','Ninja','-DCMAKE_BUILD_TYPE=Release']
if os.environ.get('TERMUX_VERSION'):
    command+=['-DCMAKE_EXE_LINKER_FLAGS=']
else:
    if sdk is None: raise RuntimeError('Android SDK path is required')
    command+=['-DCMAKE_TOOLCHAIN_FILE='+str(sdk/'ndk/27.2.12479018/build/cmake/android.toolchain.cmake'),
              '-DANDROID_ABI=arm64-v8a','-DANDROID_PLATFORM=android-26','-DANDROID_STL=c++_static']
subprocess.run(command,check=True)
subprocess.run(['cmake','--build',str(build),'--parallel','2'],check=True)
destination=output/'arm64-v8a';destination.mkdir(parents=True,exist_ok=True)
shutil.copy2(build/'libinfinichd.so',destination/'libinfinichd.so')
if os.environ.get('TERMUX_VERSION'):
    shutil.copy2(Path(os.environ['PREFIX'])/'lib/libc++_shared.so',destination/'libc++_shared.so')
    subprocess.run(['patchelf','--remove-rpath',str(destination/'libinfinichd.so')],check=True)
