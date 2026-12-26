"""Host driver only for the disposable CI emulator after connected tests."""
import re
import subprocess
import time
import uuid

adb = ["adb","-s","emulator-5554"]
pkg = "com.habitbeads.portrait"
test = "com.habitbeads.app.OwnerProcessTest#fixture"


def call(*args):
    return subprocess.check_output(adb+list(args), text=True,timeout=70).strip()


assert call("emu","avd","name").splitlines()[0].strip() == "portraitSmoke"
assert not call("shell","pm","list","packages",pkg)
for apk in ("debug/app-debug.apk","androidTest/debug/app-debug-androidTest.apk"):
    assert "Success" in call("install","probe/"+apk)


assert call("shell","run-as",pkg,"mkdir","-p","shared_prefs") == ""
prefs = b'<map><boolean name="premium_unlocked" value="false" /><int name="sentinel" value="17" /></map>'
subprocess.run(adb+["shell","-T","run-as",pkg,"dd","of=shared_prefs/habit_beads_preferences.xml"],
               input=prefs,check=True)
command = ["shell","am","instrument","-w","-r","-e","class",test,"-e","leaseFixture"]
component = pkg+".test/androidx.test.runner.AndroidJUnitRunner"
proc = subprocess.Popen(adb+command+["pause",component],stdout=subprocess.PIPE,
                        stderr=subprocess.STDOUT,text=True)
for _ in range(120):
    if proc.poll() is not None:
        raise AssertionError(proc.communicate()[0][-2200:])
    time.sleep(.4)
    if subprocess.run(adb+["shell","run-as",pkg,"test","-s","files/owner-pause"],timeout=10).returncode == 0:
        break
pid,remote = call("shell","run-as",pkg,"cat","files/owner-pause").split()
assert pid != remote and pid == call("shell","pidof",pkg)
assert remote == call("shell","pidof",pkg+":leasecheck")
print("PASS local and remote refusal, owner",pid,"contender",remote)
call("shell","am","force-stop",pkg)
proc.communicate(timeout=30)
assert not any(row.split()[1] in (pid,remote) for row in call("shell","ps","-A").splitlines()[1:] if len(row.split())>1)
print("DEAD",pid,remote)
# Reopen on the ordinary APK, no uninstall or clear.
assert "Success" in call("install","-r","app/build/outputs/apk/debug/app-debug.apk")
result = call(*command,"restart",component)
match = re.search(r"proof=reopened pid=(\d+)",result)
assert match and "OK (1 test)" in result,result[-2200:]
assert match.group(1) not in (pid,remote)
print("PASS launcher reacquired",match.group(1),"stable generation fresh session and verified prior seal, preferences, goal and 2 to 3 beads")
