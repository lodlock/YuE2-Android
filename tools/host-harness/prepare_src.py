#!/usr/bin/env python3
"""Copies yue2.cpp's src/ and patches it as yue2-runtime/src/main/cpp/CMakeLists.txt does.

Keep the two in step: the string patches below are read from that CMakeLists.txt (the set(...)
lines), so a change there shows up here, and the patch list is the YUE2_SRC_PATCHES order."""
import os, re, shutil, subprocess, sys

repo, dst = sys.argv[1], sys.argv[2]
cm = open(os.path.join(repo, "yue2-runtime/src/main/cpp/CMakeLists.txt")).read()

def cmake_str(name):
    m = re.search(r'set\(%s "((?:[^"\\]|\\.)*)"\)' % name, cm)
    if not m:
        sys.exit("prepare_src: %s not found in the runtime CMakeLists.txt" % name)
    return m.group(1).encode().decode("unicode_escape")

shutil.rmtree(dst, ignore_errors=True)
shutil.copytree(os.path.join(repo, "third_party/yue2.cpp/src"), dst)
p = os.path.join(dst, "backend.h")
s = open(p).read()
old, new = cmake_str("YUE2_THREADS_OLD"), cmake_str("YUE2_THREADS_NEW")
init = cmake_str("YUE2_INIT_OLD")
for needle in (old, init):
    if needle not in s:
        sys.exit("prepare_src: backend.h changed; update the runtime CMakeLists.txt patches")
s = s.replace(old, new).replace(init, init + "    yue2_current_label = label;  // YuE2-Android patch\n")
for inc in re.findall(r'string\(APPEND YUE2_BACKEND_H "\\n#include \\"([a-z0-9_]+\.h)\\"', cm):
    s += '\n#include "%s"  // YuE2-Android patch\n' % inc
open(p, "w").write(s)
block = re.search(r"set\(YUE2_SRC_PATCHES(.*?)\)", cm, re.S).group(1)
for name in re.findall(r"patches/(yue2-[a-z0-9-]+\.patch)", block):
    with open(os.path.join(repo, "third_party/patches", name)) as f:
        r = subprocess.run(["patch", "-p2", "--forward", "--batch", "-s"], cwd=dst, stdin=f)
    if r.returncode != 0:
        sys.exit("prepare_src: %s does not apply" % name)
    print("prepare_src: applied", name)
