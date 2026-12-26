"""Host driver only for the disposable CI emulator after connected tests."""
import subprocess
import time
import uuid

adb = ["adb","-s","emulator-5554"]
pkg = "com.habitbeads.portrait"
test = "com.habitbeads.app.data.candidate.AdoptionReliabilityTest#reliability"


def call(*args):
    return subprocess.check_output(adb+list(args), text=True,timeout=400).strip()


assert call("emu","avd","name").splitlines()[0].strip() == "portraitSmoke"
assert not call("shell","pm","list","packages",pkg)

component = pkg+".test/androidx.test.runner.AndroidJUnitRunner"


def command(sandbox,phase):
    return ["shell","am","instrument","-w","-r","-e","class",test,
            "-e","adoptionSandbox",sandbox,"-e","phase",phase,"-e","mode"]


def run(cmd,phase,mode,seen):
    result = call(*cmd,mode,component)
    proof = [line.split("proof=",1)[1] for line in result.splitlines() if "proof="+phase+" pid=" in line]
    for line in proof:
        print("OBSERVED",line)
    assert proof and "OK (1 test)" in result,result[-3000:]
    pids = {line.split("pid=")[1].split()[0] for line in proof}
    assert len(pids)==1 and seen.isdisjoint(pids)
    seen.update(pids)


def interrupt(cmd,sandbox,phase):
    proc = subprocess.Popen(adb+cmd+["pause",component],stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT,text=True)
    marker = "files/proof-"+sandbox
    for _ in range(270):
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
    return pid


def install(root):
    for apk in ("debug/app-debug.apk","androidTest/debug/app-debug-androidTest.apk"):
        assert "Success" in call("install","-r",root+"/"+apk)


failures = []
install("app/build/outputs/apk")
for trial in range(1,3):
    for phase in ("daily","scale","segments"):
        try:
            print("PROFILE",trial,phase)
            cmd = command(str(uuid.uuid4()),phase)
            seen = set()
            run(cmd,phase,"measure",seen)
            call("shell","am","force-stop",pkg)
            run(cmd,phase,"inspect",seen)
            print("PASS",phase,trial,"ordinary build and fresh process")
        except Exception as exc:
            print("FAILED",phase,exc)
            failures.append(phase)
            call("shell","am","force-stop",pkg)

install("probe")
for phase in ("before","marker","directory","schema","first_part","transaction",
              "committed","readback","first_open","full_initial","full_switch","full_edit","full_metadata",
              "segment_before","segment_sealed","segment_tx","segment_done","segment_verified","full_segment"):
    sandbox = str(uuid.uuid4())
    cmd = command(sandbox,phase)
    seen = set()
    try:
        if phase.startswith("full_"):
            run(cmd,phase,"capacity",seen)
        else:
            seen.add(interrupt(cmd,sandbox,phase))
        for _ in range(2):
            run(cmd,phase,"inspect",seen)
        print("PASS",phase,"two independent reopens")
        if phase in ("marker","directory","schema","first_part","transaction","full_initial"):
            run(cmd,phase,"repair",seen)
            run(cmd,phase,"repaired",seen)
            print("PASS",phase,"cancel, explicit resume and cold verification")
    except Exception as exc:
        call("shell","am","force-stop",pkg)
        print("FAILED",phase,exc)
        failures.append(phase)
assert not failures, failures
print("PASS 14 terminations 28 reopens 5 SQLite limits 10 capacity reopens and ordinary scale + segmentation tests")
