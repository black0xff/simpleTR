package com.simpletr.app;

import java.io.File;
import java.io.FileOutputStream;

/** غلاف PTY بلغة بايثون: يعطي السكربت طرفية حقيقية (إدخال تفاعلي، Ctrl+C، ألوان، كلمات مرور مخفية). */
final class PtyScript {
    private PtyScript() {}

    static final String VERSION = "1";

    private static final String SRC =
"# simpleTR: يشغّل أمراً داخل طرفية حقيقية (PTY) ليعمل الإدخال التفاعلي والألوان\n"
        + "import os, sys, pty, select, struct, fcntl, termios, signal, errno\n"
        + "\n"
        + "def main():\n"
        + "    argv = sys.argv[1:]\n"
        + "    if not argv:\n"
        + "        return 2\n"
        + "    try:\n"
        + "        cols = int(os.environ.get(\"COLUMNS\", \"80\")); rows = int(os.environ.get(\"LINES\", \"24\"))\n"
        + "    except ValueError:\n"
        + "        cols, rows = 80, 24\n"
        + "    master, slave = pty.openpty()\n"
        + "    try:\n"
        + "        fcntl.ioctl(slave, termios.TIOCSWINSZ, struct.pack(\"HHHH\", rows, cols, 0, 0))\n"
        + "    except Exception:\n"
        + "        pass\n"
        + "    pid = os.fork()\n"
        + "    if pid == 0:\n"
        + "        try:\n"
        + "            os.close(master)\n"
        + "            os.setsid()\n"
        + "            try:\n"
        + "                fcntl.ioctl(slave, termios.TIOCSCTTY, 0)\n"
        + "            except Exception:\n"
        + "                pass\n"
        + "            for fd in (0, 1, 2):\n"
        + "                os.dup2(slave, fd)\n"
        + "            if slave > 2:\n"
        + "                os.close(slave)\n"
        + "            os.execvp(argv[0], argv)\n"
        + "        except Exception as e:\n"
        + "            os.write(2, (\"exec failed: %s\\n\" % e).encode())\n"
        + "        os._exit(127)\n"
        + "    os.close(slave)\n"
        + "\n"
        + "    def hup(*_):\n"
        + "        try: os.kill(pid, signal.SIGHUP)\n"
        + "        except Exception: pass\n"
        + "    signal.signal(signal.SIGTERM, hup)\n"
        + "\n"
        + "    stdin_open = True\n"
        + "    status = 0\n"
        + "    out = sys.stdout.fileno()\n"
        + "    while True:\n"
        + "        fds = [master] + ([0] if stdin_open else [])\n"
        + "        try:\n"
        + "            r, _, _ = select.select(fds, [], [], 1.0)\n"
        + "        except (OSError, select.error) as e:\n"
        + "            if getattr(e, \"errno\", None) == errno.EINTR: continue\n"
        + "            break\n"
        + "        if master in r:\n"
        + "            try:\n"
        + "                data = os.read(master, 4096)\n"
        + "            except OSError:\n"
        + "                data = b\"\"\n"
        + "            if not data:\n"
        + "                break\n"
        + "            while data:\n"
        + "                try:\n"
        + "                    n = os.write(out, data); data = data[n:]\n"
        + "                except OSError as e:\n"
        + "                    if e.errno == errno.EINTR: continue\n"
        + "                    return 1\n"
        + "        if 0 in r:\n"
        + "            try:\n"
        + "                d = os.read(0, 4096)\n"
        + "            except OSError:\n"
        + "                d = b\"\"\n"
        + "            if not d:\n"
        + "                stdin_open = False\n"
        + "            else:\n"
        + "                try: os.write(master, d)\n"
        + "                except OSError: pass\n"
        + "    try:\n"
        + "        _, st = os.waitpid(pid, 0)\n"
        + "        status = (os.WEXITSTATUS(st) if os.WIFEXITED(st) else 128 + os.WTERMSIG(st))\n"
        + "    except Exception:\n"
        + "        status = 0\n"
        + "    return status\n"
        + "\n"
        + "sys.exit(main())\n";

    /** يكتب الغلاف في مجلد التطبيق (يظهر داخل البيئة باسم /app_files/ptyrun.py). */
    static void install(File filesDir) {
        File f = new File(filesDir, "ptyrun.py");
        try {
            if (f.exists() && f.length() == SRC.getBytes("UTF-8").length) return;
            try (FileOutputStream o = new FileOutputStream(f)) {
                o.write(SRC.getBytes("UTF-8"));
            }
        } catch (Exception ignored) {}
    }
}
