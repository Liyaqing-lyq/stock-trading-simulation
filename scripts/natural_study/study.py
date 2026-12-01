"""十公司 V25 正式自然实验；prepare/run/check/report 依次准备、运行、核验或重算。
用法：python -B scripts/natural_study/study.py ACTION SHA [calibration|evaluation-1|evaluation-2|all]
prepare 与 check/report 无外发。run 从进程环境 STOCK_STUDY_KEY_FILE 读取 KeySlots 文件位置。
"""
import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from xml.etree import ElementTree as ET
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
CYCLE = REPO / "logs/operating-cycle"
SHARED = CYCLE / "20261128-v24-natural-study"
STUDY = CYCLE / "20261201-v25-natural-study"
MODE = "TEN_COMPANY_BOARD_AUDIENCE_STUDY"
RUN = "web-ten-company-autonomy-v25"
RUNS = {MODE: RUN}
NEW_POLICIES = {"board-material-audience": "eligible-seats-at-registration-v1",
                "bank-resolution-payments": "beneficiary-claims-v1"}

spec = importlib.util.spec_from_file_location("v24_evidence", SHARED / "study.py")
evidence = importlib.util.module_from_spec(spec)
spec.loader.exec_module(evidence)
# 封卷复算只需以本次模式取得期望 runId；旧版本模块的独立实例仍保留其自身身份表。
evidence.RUNS[MODE] = RUN
DAYS, DAY = evidence.DAYS, evidence.DAY
config, read, save, digest, need = evidence.config, evidence.read, evidence.save, evidence.digest, evidence.need
verify_envelope, frozen_target_rule = evidence.verify_envelope, evidence.frozen_target_rule
PROBE = "edu.cufe.auction.web.AutonomousLifecycleProbe"


def reporting_sources():
    return {**evidence.reporting_sources(),
            **{str(p.relative_to(REPO).as_posix()): digest(p) for p in
               (Path(__file__), HERE / "StrictStudyReopen.java", HERE / "windows-security.properties",
                SHARED / "study.py")}}


def frozen_mode(frozen):
    manifest = (frozen / "src/main/java/edu/cufe/auction/world/RunManifest.java").read_text("utf8")
    need(re.search(r'BOARD_AUDIENCE_RUN_ID\s*=\s*"web-ten-company-autonomy-v25"', manifest),
         "冻结源码没有 V25 正式身份")
    return MODE


def java_transport(java):
    if os.name != "nt":
        return [], {}
    # 与本项目历次真实运行使用相同的 Windows 强随机源和 JDK 根证书库。
    security = HERE / "windows-security.properties"
    trust = java.parent.parent / "lib/security/cacerts"
    options = ["-Djava.security.properties=" + str(security), "-Djavax.net.ssl.trustStore=" + str(trust),
               "-Djavax.net.ssl.trustStoreType=JKS"]
    return options, {"securityPropertiesSha256":digest(security),"jdkTrustStoreSha256":digest(trust)}


def freeze(sha):
    proof_dir = CYCLE / ("20261127-verification-" + sha[:7])
    f = proof_dir / "frozen"
    record = read(proof_dir / "exit.json")
    need(record.get("source") == sha and all(type(record.get(k)) is int and record[k] == 0
         for k in ("verify", "javadoc")), "等待该冻结提交完成课程验收与 JavaDoc")
    readers = reporting_sources()
    with ZipFile(proof_dir / "source.zip") as archive:
        need(archive.comment.decode("ascii") == sha, "源码 ZIP 身份不同")
        evidence.source_matches(f, archive, sha)
        tree = evidence.git("ls-tree","-rz",sha,"--",*readers)
        tracked = {}
        for entry in tree.split(b"\0"):
            if entry:
                meta, path = entry.split(b"\t",1)
                tracked[path.decode("utf8")] = meta.split()[2]
        need(set(tracked)==set(readers), "报告或严开程序未全部纳入冻结提交")
        for name in readers:
            frozen_bytes = (f / name).read_bytes()
            normalized = frozen_bytes.replace(b"\r\n",b"\n")
            object_ids = {hashlib.sha1(b"blob "+str(len(b)).encode()+b"\0"+b).hexdigest().encode()
                          for b in (frozen_bytes,normalized)}
            need(tracked[name] in object_ids, "工具不匹配冻结 Git 对象 " + name)
            need((REPO / name).read_bytes().replace(b"\r\n", b"\n") == frozen_bytes.replace(b"\r\n", b"\n")
                 and frozen_bytes == archive.read(name),
                 "工具与冻结源码不同 " + name)
    frozen_mode(f)
    prereg = (f / evidence.PREREG).read_text("utf8")
    need(RUN in prereg and all(s in prereg for pair in NEW_POLICIES.items() for s in pair), "缺少 V25 预注册政策")
    rule = frozen_target_rule(f)
    need(rule == evidence.MEASURED_FAIL_RULE, "传输故障规则不同")
    suite = ET.parse(f / "target/surefire-reports" / ("TEST-" + evidence.FROZEN_TEST + ".xml")).getroot()
    need(int(suite.get("tests")) > 0 and all(suite.get(k) == "0" for k in ("failures","errors","skipped")),
         "冻结的传输测试没有完整通过")
    props = {p.get("name"): p.get("value") for p in suite.find("properties")}
    raw = props["java.class.path"]
    need(raw == props["surefire.test.class.path"] and Path(props["basedir"]).resolve() == f.resolve(),
         "冻结测试类路径不一致")
    parts = raw.split(os.pathsep)
    if parts[-1] == "":
        parts.pop()
    need(all(Path(p).is_absolute() for p in parts), "类路径含非绝对项")
    paths = [Path(p).resolve(strict=True) for p in parts]
    repo = Path(props["localRepository"]).resolve(strict=True)
    need(paths[:2] == [(f / "target" / n).resolve() for n in ("test-classes","classes")]
         and len(paths)>2 and len(paths)==len(set(paths))
         and all(p.is_relative_to(repo) and p.suffix==".jar" for p in paths[2:]), "类路径与冻结构建不符")
    java = Path(props["java.home"]) / "bin" / ("java.exe" if os.name=="nt" else "java")
    probe = paths[0] / (PROBE.replace(".", "/") + ".class")
    need(MODE.encode() in probe.read_bytes() and rule.encode() in
         (probe.parent / "TargetTransportPolicy.class").read_bytes(), "冻结探针没有正式入口或故障策略")
    manifest = (paths[1] / "edu/cufe/auction/world/RunManifest.class").read_bytes()
    need(all(v.encode() in manifest for kv in {**evidence.EDITORIAL_SOURCE_POLICIES, **NEW_POLICIES}.items()
             for v in kv), "冻结清单缺少预注册政策")
    cp = os.pathsep.join(map(str,paths))
    facts = dict(source=sha,mode=MODE,runId=RUN,targets=DAYS,transportFailurePolicy=rule,
                 java=str(java.resolve(strict=True)),classpathSha256=hashlib.sha256(cp.encode()).hexdigest(),
                 javaTransport=java_transport(java)[1],classesSha256=evidence.fingerprint_outputs(paths[:2]),dependencies={str(p):digest(p) for p in paths[2:]},
                 preregistrationSha256=digest(f / evidence.PREREG),reportingSources=readers)
    return f, facts, cp


def prepare(folder, facts, cp):
    if folder.exists():
        verify_prepared(folder, facts, cp)
        return
    folder.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=folder.parent) as tmp:
        stage = Path(tmp) / "prepared"
        stage.mkdir()
        for name in DAYS:
            save(stage / (name+".json"), config(facts["source"],name,mode=MODE))
        save(stage/"prepared.json",facts)
        (stage/"classpath.txt").write_text(cp,encoding="utf8")
        stage.rename(folder)


def verify_prepared(folder, facts, cp):
    need(read(folder/"prepared.json") == facts and (folder/"classpath.txt").read_text("utf8") == cp,
         "准备之后冻结构建或工具发生变化")
    for name in DAYS:
        need(read(folder/(name+".json")) == config(facts["source"],name,mode=MODE), "初始配置与预注册不符")


def strict_reopen(out, f, facts, cp):
    api = evidence.runpy.run_path(str(f / "scripts/audit_ten_company_run.py"))
    journal = out / "world.journal"
    audit = api["audit"](journal)
    opening = audit["opening"]
    need(audit["runId"] == RUN and opening["timeMillis"] == 0 and len(opening["naturalPersons"]) == 61
         and opening["systemPublishers"] == ["research-system"], "自然样本开局不符")
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        copy = Path(tmp) / "world.journal"
        shutil.copyfile(journal,copy)
        result = subprocess.run([facts["java"],"-Xmx2048m","-Dfile.encoding=UTF-8","-Dstdout.encoding=UTF-8",
                                 "-Djava.io.tmpdir="+tmp,"-cp",cp,str(HERE/"StrictStudyReopen.java"),str(copy),str(out)],
                                cwd=tmp,capture_output=True)
        need(result.returncode==0,"Java 严开失败 "+result.stderr.decode("utf8","replace")[-3000:])
        proof = json.loads(result.stdout)
        need(digest(copy)==audit["journalSHA256"]==digest(journal), "封卷严开前后字节不同")
    need(proof["runId"] == RUN and proof["position"] == audit["lastPosition"]
         and proof["timeMillis"] == audit["lastTimeMillis"]
         and proof["openingPolicies"] == {**evidence.EDITORIAL_SOURCE_POLICIES, **NEW_POLICIES}, "原生复算与严开终点不符")
    proof.update(journalSha256=audit["journalSHA256"],copyAfterReopenSha256=audit["journalSHA256"],
                 verifiedAgainstCommit=facts["source"],strictReopenSourceSha256=digest(HERE/"StrictStudyReopen.java"),
                 classpathSha256=facts["classpathSha256"])
    return proof


def segments(folder, name, f, facts, cp):
    previous = None
    for index in range(1, 1000):
        out = folder / f"{name}-s{index:03d}"
        receipt = lambda suffix: Path(str(out)+suffix)
        files = (out,receipt(".process.log"),receipt(".process.json"),receipt(".exit.json"))
        if not any(p.exists() for p in files):
            need(not receipt(".strict-reopen.json").exists(), "封卷收据缺少原件")
            return "NEW",out,previous
        need(all(p.exists() for p in files), "已有样本段尚未封卷，不能再次启动 "+out.name)
        cfg = config(facts["source"],name,previous,MODE)
        result = verify_envelope(out,cfg,previous,facts["transportFailurePolicy"])
        proof = strict_reopen(out,f,facts,cp)
        seal = receipt(".strict-reopen.json")
        if seal.exists(): need(read(seal)==proof, "原严格重开收据不同")
        else: save(seal,proof)
        stop = result["probeStop"]
        if stop=="TARGET_REACHED":
            need(result["autonomy"]["reason"]==stop and proof["timeMillis"]==cfg["targetMillis"], "未到预注册终点")
            return "DONE",out,previous
        need(stop=="SAFE_CHECKPOINT" and result["autonomy"]["reason"] in ("STOPPED","NOT_STARTED")
             and proof["timeMillis"]<cfg["targetMillis"], "故障或非安全停点，禁止续行 "+stop)
        previous=out
    raise ValueError("段号超出报告工具支持范围")


def launch(out, previous, name, facts, cp):
    key = os.environ.get("STOCK_STUDY_KEY_FILE")
    need(key and Path(key).is_file(), "run 需要 STOCK_STUDY_KEY_FILE 指向 KeySlots 文件")
    key_path = Path(key).resolve()
    cfg = config(facts["source"],name,previous,MODE)
    config_path = out.parent/((out.name+"-resume") if previous else name)
    config_path = config_path.with_suffix(".json")
    if previous and not config_path.exists(): save(config_path,cfg)
    need(read(config_path)==cfg, "续行配置与原样本不符")
    with Path(str(out)+".process.log").open("xb") as log:
        options, transport = java_transport(Path(facts["java"]))
        need(transport == facts["javaTransport"], "Java 根证书或安全配置自冻结后已变")
        process=subprocess.Popen([facts["java"],"-Xmx2048m","-Dfile.encoding=UTF-8",*options,"-cp",cp,PROBE,
                                  str(out),str(key_path),str(config_path)],cwd=REPO,stdout=log,stderr=log,
                                 creationflags=getattr(subprocess,"CREATE_NO_WINDOW",0))
        save(Path(str(out)+".process.json"),dict(pid=process.pid,mode=MODE,maxHttpCalls=0,sourceCommit=facts["source"]))
        code=process.wait()
    save(Path(str(out)+".exit.json"),dict(code=code,signal=None))
    need(code==0,"模型运行未正常结束 "+out.name)


def check_calibration(name, inspect):
    if name != "calibration":
        need(inspect("calibration")[0]=="DONE","90 日校准尚未到期，评价不能启动")


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action",choices=("prepare","run","check","report"))
    parser.add_argument("sha")
    parser.add_argument("sample",nargs="?",choices=(*DAYS,"all"))
    args=parser.parse_args()
    sha=evidence.resolve_sha(args.sha)
    f,facts,cp=freeze(sha)
    folder=STUDY/sha
    if args.action=="prepare":
        prepare(folder,facts,cp)
        print("PREPARED",folder)
        return
    need(args.sample,"请选择样本或 all")
    verify_prepared(folder,facts,cp)
    inspect=lambda name:segments(folder,name,f,facts,cp)
    completed,incomplete={},{}
    for name in DAYS if args.sample=="all" else (args.sample,):
        if args.action=="run" and "calibration" not in completed:
            check_calibration(name,inspect)
        try:
            state,out,previous=inspect(name)
        except (OSError,ValueError,KeyError,subprocess.SubprocessError) as failure:
            if args.action!="report":raise
            incomplete[name]=dict(status="UNVERIFIED",verificationError=str(failure))
            continue
        if args.action=="run" and state=="NEW":
            launch(out,previous,name,facts,cp)
            state,out,previous=inspect(name)
            need(state=="DONE","已安全停点。再次 run 可继续 "+name)
        print(name,state,out,flush=True)
        if state=="DONE":completed[name]=out
        else:incomplete[name]=dict(status="SAFE_CHECKPOINT" if previous else "NOT_STARTED",
                                   segment=str(previous) if previous else None)
    if args.action in ("run","report"):
        import final_reports
        final_reports.finish(f,folder,sha,completed,args.sample=="all",incomplete)


# 分析器通过 import study 复用本版的模式、已封卷回执和报告来源校验。
sys.path.append(str(SHARED))
if __name__=="__main__":
    sys.modules["study"] = sys.modules[__name__]
    try:
        main()
    except (OSError,ValueError,KeyError,subprocess.SubprocessError) as exc:
        sys.exit(str(exc))
