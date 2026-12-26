"""Host driver only for the disposable CI emulator after connected tests."""
import re
import sys
import subprocess
import time
import uuid

adb = ["adb","-s","emulator-5554"]
pkg = "com.habitbeads.portrait"
test = "com.habitbeads.app.data.candidate.ActivationTest#processProbe"


def call(*args):
    return subprocess.check_output(adb+list(args), text=True,timeout=70).strip()


assert call("emu","avd","name").splitlines()[0].strip() == "portraitSmoke"
if sys.argv[1:] != ["combined"]:
    assert not call("shell","pm","list","packages",pkg)
    for apk in ("debug/app-debug.apk","androidTest/debug/app-debug-androidTest.apk"):
        assert "Success" in call("install","probe/"+apk)

for phase in ("stage","switch_tx","switch_done","edit_row","edit_tx","edit_done","edit_verified","undo_tx","undo_done",
              "metadata_row","metadata_tx","metadata_done","metadata_verified"):
    sandbox = str(uuid.uuid4())
    command = ["shell","am","instrument","-w","-r","-e","class",test,
               "-e","activationSandbox",sandbox,"-e","phase",phase,"-e","mode"]
    component = pkg+".test/androidx.test.runner.AndroidJUnitRunner"
    proc = subprocess.Popen(adb+command+["pause",component],stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT,text=True)
    marker = "files/proof-"+sandbox
    for _ in range(90):
        if proc.poll() is not None:
            raise AssertionError(proc.communicate()[0][-1800:])
        time.sleep(.4)
        if subprocess.run(adb+["shell","run-as",pkg,"test","-s",marker],timeout=10).returncode == 0:
            break
    point,pid = call("shell","run-as",pkg,"cat",marker).split()
    assert point == phase and pid.isdigit() and call("shell","pidof",pkg) == pid
    call("shell","am","force-stop",pkg)
    proc.communicate(timeout=30)
    assert not any(row.split()[1]==pid for row in call("shell","ps","-A").splitlines()[1:] if len(row.split())>1)
    print("DEAD",phase,pid)
    seen = {pid}
    for _ in range(2):
        result = call(*command,"inspect",component)
        match = re.search("proof="+phase+r" epoch=(\d+) pid=(\d+)",result)
        assert match and "OK (1 test)" in result,result[-1800:]
        epoch, fresh = match.groups()
        assert fresh not in seen
        seen.add(fresh)
        print("PASS",phase,"epoch",epoch,"restart PID",fresh)
print("PASS 13 terminations and 26 independent reopens")
