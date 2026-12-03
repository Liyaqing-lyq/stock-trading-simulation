"""仅运行零决定夹具和截止报告。--build 提供已通过分项测试的 V25 Maven 构建。"""
import argparse
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

import study
import final_reports


class SampleGate(unittest.TestCase):
    def test_evaluations_wait_for_sealed_calibration(self):
        for name in ("evaluation-1","evaluation-2"):
            with self.subTest(sample=name), self.assertRaisesRegex(ValueError,"90 日校准"):
                study.check_calibration(name, lambda sample: ("NEW",None,None))
            study.check_calibration(name, lambda sample: ("DONE",None,None))

    def test_clean_starts_and_changed_config(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder=Path(tmp)/"study"
            facts={"source":"1"*40}
            study.prepare(folder,facts,"fake-test-classpath")
            study.verify_prepared(folder,facts,"fake-test-classpath")
            for name,days in study.DAYS.items():
                cfg=study.read(folder/(name+".json"))
                self.assertEqual(cfg,study.config(facts["source"],name,mode=study.MODE))
                self.assertEqual(cfg["targetMillis"],days*study.DAY)
                self.assertEqual((cfg["seed"],cfg["maxHttpCalls"],cfg["wallMinutes"]),(None,0,0))
                self.assertNotIn("persons",cfg)
            cfg["seed"]=str(folder/"calibration-s001")
            (folder/"evaluation-2.json").write_text(json.dumps(cfg),"utf8")
            with self.assertRaisesRegex(ValueError,"初始配置"):study.verify_prepared(folder,facts,"fake-test-classpath")

    def test_existing_unsealed_segment_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder=Path(tmp)
            (folder/"calibration-s001.process.log").touch()
            with self.assertRaisesRegex(ValueError,"尚未封卷"):
                study.segments(folder,"calibration",None,{},None)


def zero_decisions(build):
    api=final_reports.readers(build)
    java,cp=api.owner.build_runtime(build)
    with tempfile.TemporaryDirectory() as tmp:
        root=Path(tmp)
        out=root/"controlled-opening"
        subprocess.run([java,"-Dfile.encoding=UTF-8","-cp",cp,str(study.HERE/"ControlledOpening.java"),str(out)],check=True)
        facts=dict(source="controlled",java=str(java),classpathSha256=study.hashlib.sha256(cp.encode()).hexdigest())
        proof=study.strict_reopen(out,build,facts,cp)
        assert proof["runId"]==study.RUN and proof["position"]==53 and proof["segmentProviderAttempts"]==0
        report=final_reports.render(api,build,out/"world.journal",root/"cut",root,out,proof["timeMillis"])
        assert report["runId"]==study.RUN and report["registeredOwners"]==91 and report["cashAccounts"]==64
        broken=study.read(out/"result.json")
        broken["admin"]["position"]=str(proof["position"]+1)
        (out/"result.json").write_text(json.dumps(broken),"utf8")
        try:
            study.strict_reopen(out,build,facts,cp)
        except ValueError:
            pass
        else:
            raise AssertionError("严开接受了错误终点")
        print(json.dumps(dict(controlledPosition=proof["position"],timeMillis=proof["timeMillis"],
                             checkedTables=sorted(p.name for p in (root/"cut").iterdir()),
                             externalCalls=0,worldExperiments=0),ensure_ascii=False))


if __name__=="__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build",type=Path)
    args=parser.parse_args()
    result=unittest.TextTestRunner().run(unittest.defaultTestLoader.loadTestsFromTestCase(SampleGate))
    if not result.wasSuccessful():sys.exit(1)
    if args.build:zero_decisions(args.build.resolve(strict=True))
