#!/usr/bin/env python3
# تشخيص "Bad system call" بدون bash (لأن bash هو الذي يموت). شغّله من التطبيق كأي سكربت بايثون.
# يجرّب كل نداء نظام حديث في عملية مستقلة: لو ماتت بالإشارة 31 (SIGSYS) فالنداء ممنوع على جهازك.
import ctypes, os, platform, subprocess, sys

G, R, Y, Z = "\033[1;32m", "\033[1;31m", "\033[1;33m", "\033[0m"
arch = platform.machine()
print("arch:", arch, "| python:", sys.version.split()[0])

# أرقام النداءات ≥ 424 موحّدة بين arm64 وx86_64
CALLS = [
    ("faccessat2  (musl>=1.2.5: bash/eaccess)", 439, "AT_FDCWD,'/bin/sh',1,0x200"),
    ("close_range", 436, "3,4,0"),
    ("clone3      (glibc>=2.34)", 435, "0,0"),
    ("openat2", 437, "-100,'/bin/sh',0,0"),
    ("pidfd_open", 434, "1,0"),
    ("epoll_pwait2", 441, "0,0,0,0,0,0"),
    ("fchmodat2", 452, "-100,'/nonexistent',0o644,0"),
    ("statx", 291 if arch in ("aarch64", "arm64") else 332, "-100,'/',0,0,0"),
    ("rseq", 293 if arch in ("aarch64", "arm64") else 334, "0,0,0,0"),
]

def probe(num, args):
    code = ("import ctypes,sys\n"
            "AT_FDCWD=-100\n"
            "l=ctypes.CDLL(None,use_errno=True)\n"
            "def S(x):\n"
            "    return x.encode() if isinstance(x,str) else x\n"
            "a=[S(v) for v in (%s,)]\n"
            "r=l.syscall(%d,*a)\n"
            "print(r,ctypes.get_errno())\n") % (args, num)
    p = subprocess.run([sys.executable, "-c", code], capture_output=True, text=True)
    if p.returncode == -31:
        return "BAD", "SIGSYS (ممنوع)"
    return "ok", p.stdout.strip() or ("rc=%d" % p.returncode)

print()
bad = []
for name, num, args in CALLS:
    st, info = probe(num, args)
    if st == "BAD":
        bad.append(name.split()[0])
        print("%s[BAD ]%s %-42s %s" % (R, Z, name, info))
    else:
        print("%s[ ok ]%s %-42s (ret, errno) = %s" % (G, Z, name, info))

print()
print("-- اختبار الأوامر الفعلية --")
def run(desc, cmd, env=None):
    e = dict(os.environ); e.update(env or {})
    p = subprocess.run(cmd, capture_output=True, text=True, env=e)
    tag = (R + "[BAD ]" if p.returncode == -31 else G + "[ ok ]") + Z
    print("%s %-34s rc=%s" % (tag, desc, p.returncode))

run("sh -c true", ["/bin/sh", "-c", "true"])
run("bash -c true (يبحث في PATH)", ["/bin/bash", "-c", "command -v ls >/dev/null"])
fix = "/usr/local/lib/simpletr_fix.so"
if os.path.exists(fix):
    run("bash مع ملحق التوافق", ["/bin/bash", "-c", "command -v ls >/dev/null"], {"LD_PRELOAD": fix})
else:
    print(Y + "[ -- ]" + Z + " ملحق التوافق غير مبني بعد (يُبنى تلقائياً عند أول تشغيل بالنسخة الجديدة)")

print()
if "faccessat2" in bad:
    print(Y + "التشخيص: faccessat2 ممنوع على جهازك، وهذا ما يقتل bash. النسخة المعدّلة من التطبيق تعالجه تلقائياً." + Z)
elif bad:
    print(Y + "نداءات ممنوعة: " + ", ".join(bad) + " — أرسل لي هذا الناتج." + Z)
else:
    print("لا نداء ممنوع بين المُختبَرة؛ أرسل لي هذا الناتج كاملاً.")
