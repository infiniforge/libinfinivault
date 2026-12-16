#!/usr/bin/env python3
"""Build-source view for the pinned standalone MAME CHD encoder."""
from pathlib import Path
import sys
root=Path(__file__).resolve().parents[1]
source=root/'third_party/chdman'
output=Path(sys.argv[1]).resolve()
output.mkdir(parents=True,exist_ok=True)
for name in ('src','3rdparty'):
    target=output/name
    if not target.exists(): target.symlink_to(source/name, target_is_directory=True)
for path in [source/'CMakeLists.txt', *source.glob('cmake_subdirs/**/CMakeLists.txt')]:
    text=path.read_text()
    text=text.replace('target_link_libraries(chdman PRIVATE pthread util)','target_link_libraries(chdman PRIVATE pthread)')
    text=text.replace('-Wno-unused-function -O0','-Wno-unused-function -O2')
    text=text.replace('add_executable(chdman','add_executable(chdman')
    target=output/path.relative_to(source)
    target.parent.mkdir(parents=True,exist_ok=True)
    target.write_text(text)
with (output/'CMakeLists.txt').open('a') as file:
    file.write('\nset_target_properties(chdman PROPERTIES OUTPUT_NAME "libinfinichd.so")\n')
    file.write('target_link_options(chdman PRIVATE "-Wl,-z,max-page-size=16384")\n')
