from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import shutil
import tempfile
import unittest
from zipfile import ZipFile

from weflow_importer import ImporterError, export_file, inspect_catalog, load_catalog, main, select_contacts


ROOT = Path(__file__).resolve().parent
FIXTURE = ROOT / "examples" / "weflow"


class ImporterTest(unittest.TestCase):
    def check_package(self, path):
        with ZipFile(path) as package:
            self.assertIsNone(package.testzip())
            self.assertCountEqual(package.namelist(), [
                "manifest.json", "messages/0001.jsonl", "messages/0002.jsonl",
            ])
            self.assertEqual(json.loads(package.read("manifest.json")), {
                "schemaVersion": 1,
                "workspaces": [
                    {"sourceAccountId": "wxid_demo_self", "sourceConversationId": "wxid_demo_lan",
                     "displayName": "林岚", "messagesFile": "messages/0001.jsonl"},
                    {"sourceAccountId": "wxid_demo_self", "sourceConversationId": "wxid_demo_zhou",
                     "displayName": "周舟", "messagesFile": "messages/0002.jsonl"},
                ],
            })
            first = package.read("messages/0001.jsonl").decode("utf-8").splitlines()
            second = package.read("messages/0002.jsonl").decode("utf-8").splitlines()
            self.assertEqual([json.loads(line) for line in first], [
                {"sourceMessageId": "00070001", "senderId": "wxid_demo_lan", "timestamp": 1700000000,
                 "text": "周六去看展吗？"},
                {"sourceMessageId": "00070002", "senderId": "wxid_demo_self", "timestamp": 1700000030,
                 "text": "可以。\n下午两点在门口见。"},
            ])
            self.assertEqual([json.loads(line) for line in second], [
                {"sourceMessageId": None, "senderId": "wxid_demo_zhou", "timestamp": 1700000100,
                 "text": "我把活动清单写好了。"},
                {"sourceMessageId": "9007199254740993", "senderId": "wxid_demo_self", "timestamp": 1700000150,
                 "text": "收到，谢谢！🙂"},
            ])

    def test_example_and_cli_package(self):
        self.check_package(ROOT / "examples" / "two-contacts.wxreply.zip")
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "重建.wxreply.zip"
            stdout = io.StringIO()
            with redirect_stdout(stdout):
                status = main(["--source", str(FIXTURE), "export", "7", "12", "-o", str(output)])
            self.assertEqual(status, 0)
            stats = json.loads(stdout.getvalue())
            self.assertEqual(stats, {"workspaces": 2, "messages": {
                "kept": 4, "nonText": 1, "blankText": 1, "invalid": 0, "missingIds": 1,
            }})
            self.check_package(output)

    def test_selection_and_source_guard(self):
        catalog = load_catalog(FIXTURE)
        selected = select_contacts(catalog, [12])
        with self.assertRaises(ImporterError):
            select_contacts(catalog, [12, 12])
        with self.assertRaises(ImporterError):
            select_contacts(catalog, [100])
        with self.assertRaises(ImporterError):
            export_file(FIXTURE, selected, FIXTURE / "导出JSON" / "包.wxreply.zip")
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "one.wxreply.zip"
            self.assertEqual(export_file(FIXTURE, selected, output)["workspaces"], 1)
            with ZipFile(output) as package:
                workspaces = json.loads(package.read("manifest.json"))["workspaces"]
                self.assertEqual([row["sourceConversationId"] for row in workspaces], ["wxid_demo_zhou"])
            before = output.read_bytes()
            with self.assertRaises(ImporterError):
                export_file(FIXTURE, selected, output)
            self.assertEqual(output.read_bytes(), before)

    def test_antigravity_profile_maps_to_selected_wechat_id_without_prompt(self):
        catalog = load_catalog(FIXTURE)
        with tempfile.TemporaryDirectory() as directory:
            parent = Path(directory)
            root = parent / "档案"
            contact = root / "01_林岚"
            contact.mkdir(parents=True)
            (root / "我的资料.md").write_text("## 可聊的个人信息\n喜欢画画\n## 说话习惯\n短句少用句号", encoding="utf-8")
            (contact / "01_画像.md").write_text("熟人", encoding="utf-8")
            (contact / "02_备忘.md").write_text("## 共同经历\n- 看过画展", encoding="utf-8")
            (contact / "03_语言指纹.md").write_text("## 一、风格\n短句\n## 二、真实示例\n```text\n行啊\n```", encoding="utf-8")
            (contact / "05_系统提示词.md").write_text("不可导入的原提示词", encoding="utf-8")
            output = parent / "档案.wxreply.zip"
            result = export_file(FIXTURE, select_contacts(catalog, [7, 12]), output, profiles_root=root)
            self.assertEqual(result["contactProfiles"], ["林岚"])
            with ZipFile(output) as package:
                manifest = json.loads(package.read("manifest.json"))
            self.assertEqual(manifest["schemaVersion"], 2)
            self.assertEqual(manifest["personalProfile"]["style"], "短句少用句号")
            known, other = manifest["workspaces"]
            self.assertEqual(known["sourceConversationId"], "wxid_demo_lan")
            self.assertEqual(known["profile"]["examples"], "行啊")
            self.assertNotIn("profile", other)
            self.assertNotIn("不可导入的原提示词", str(manifest))

    def test_rejected_selected_file_preserves_existing_output(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "weflow"
            shutil.copytree(FIXTURE, source)
            (source / "导出JSON" / "0012.json").write_text("{}", encoding="utf-8")
            catalog = load_catalog(source)
            self.assertEqual(inspect_catalog(catalog)["rejectedFiles"], 1)
            selected = select_contacts(catalog, [7, 12])
            output = root / "existing.wxreply.zip"
            output.write_bytes(b"original")
            with self.assertRaises(ImporterError):
                export_file(source, selected, output, overwrite=True)
            self.assertEqual(output.read_bytes(), b"original")
            self.assertCountEqual(root.iterdir(), [source, output])


if __name__ == "__main__":
    unittest.main()
