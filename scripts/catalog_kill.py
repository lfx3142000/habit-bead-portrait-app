"""Host driver only for the disposable CI emulator after connected tests."""
import re
import subprocess
import time
import uuid

adb = ["adb","-s","emulator-5554"]
pkg = "com.habitbeads.portrait"
test = "com.habitbeads.app.data.candidate.CandidateRepositoryTest#catalogProcessProbe"


def call(*args):
    return subprocess.check_output(adb+list(args), text=True,timeout=70).strip()


assert call("emu","avd","name").splitlines()[0].strip() == "portraitSmoke"
assert not call("shell","pm","list","packages",pkg)
for apk in ("debug/app-debug.apk","androidTest/debug/app-debug-androidTest.apk"):
    assert "Success" in call("install","probe/"+apk)

common = ["presync","synced","verified","inserted","committed","readback","returned"]
for phase in ["first_"+s for s in common+["directory","schema"]] + ["append_"+s for s in common+["full"]]:
    sandbox = str(uuid.uuid4())
    command = ["shell","am","instrument","-w","-r","-e","class",test,
               "-e","catalogSandbox",sandbox,"-e","phase",phase,"-e","mode"]
    component = pkg+".test/androidx.test.runner.AndroidJUnitRunner"
    if phase == "append_full":
        result = call(*command,"pause",component)
        assert "OK (1 test)" in result,result[-1800:]
        print("PASS injected fsync ENOSPC")
        continue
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
    assert point == phase.split("_")[1] and pid.isdigit() and call("shell","pidof",pkg) == pid
    call("shell","am","force-stop",pkg)
    proc.communicate(timeout=30)
    assert not any(row.split()[1]==pid for row in call("shell","ps","-A").splitlines()[1:] if len(row.split())>1)
    print("DEAD",phase,pid)
    seen = {pid}
    for mode in ("inspect","log"):
        result = call(*command,mode,component)
        match = re.search("proof="+phase+r" epoch=(\d+) pid=(\d+)",result)
        assert match and "OK (1 test)" in result,result[-1800:]
        epoch, fresh = match.groups()
        assert fresh not in seen
        seen.add(fresh)
        print("PASS",phase,"epoch",epoch,"restart PID",fresh)
print("PASS 16 terminations and 32 independent reopens")
