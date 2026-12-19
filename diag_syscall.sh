#!/bin/bash
# تشخيص "Bad system call": يجرّب كل أمر يستخدمه السكربت ويحدد أيها يُقتل بـ SIGSYS (الرمز 159)
t() { local d="$1"; shift; "$@" >/dev/null 2>&1 </dev/null; local rc=$?
  if [ $rc -eq 159 ]; then printf '\033[1;31m[BAD ]\033[0m %s  (SIGSYS)\n' "$d"
  else printf '\033[1;32m[ ok ]\033[0m %s  rc=%s\n' "$d" "$rc"; fi; }
t "bash"            bash -c 'true'
t "fork/subshell"   bash -c 'x=$(echo hi); [ "$x" = hi ]'
t "process subst"   bash -c 'mapfile -t a < <(echo a); [ ${#a[@]} -eq 1 ]'
t "mktemp"          mktemp -u
t "awk"             awk 'BEGIN{print 1}'
t "sort/head"       bash -c 'printf "b\na\n" | sort -u | head -c 10'
t "tput cols"       tput cols
t "read -rsn1"      bash -c 'echo x | { IFS= read -rsn1 c; }'
t "history"         bash -c 'set -o history; history -c'
t "ssh -V"          ssh -V
t "sshpass -V"      sshpass -V
t "sshpass+ssh"     sshpass -p x ssh -o ConnectTimeout=2 -o StrictHostKeyChecking=no root@127.0.0.1 true
t "ssh askpass"     env SSH_ASKPASS=/bin/true SSH_ASKPASS_REQUIRE=force DISPLAY=:0 ssh -o ConnectTimeout=2 -o StrictHostKeyChecking=no root@127.0.0.1 true
t "python pty"      python3 -c 'import pty,os; m,s=pty.openpty()'
t "python fork+setsid" python3 -c 'import os; pid=os.fork(); (os.setsid() if pid==0 else None); os._exit(0) if pid==0 else os.waitpid(pid,0)'
echo; echo "أرسل لي هذا الناتج."
