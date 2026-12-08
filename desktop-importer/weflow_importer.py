"""Read WeFlow exports and optional Antigravity profiles into wxreply packages."""

import argparse
from collections import Counter
from dataclasses import dataclass
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import zipfile


DEFAULT_SOURCE = Path(__file__).resolve().parents[2] / "微信聊天记录"
PACKAGE_SUFFIX = ".wxreply.zip"


class ImporterError(Exception):
    pass


@dataclass(frozen=True)
class Contact:
    index: int
    account_id: str
    conversation_id: str
    display_name: str
    export_file: Path


@dataclass
class Catalog:
    contacts: dict[int, Contact]
    sessions: int
    numbered_files: int
    missing_files: int
    unsupported_sessions: int
    unlinked_files: int

    def counts(self):
        return {
            "sessions": self.sessions,
            "numberedFiles": self.numbered_files,
            "availableContacts": len(self.contacts),
            "missingFiles": self.missing_files,
            "unsupportedSessions": self.unsupported_sessions,
            "unlinkedFiles": self.unlinked_files,
        }


def read_json(path, label):
    try:
        with path.open(encoding="utf-8-sig") as source:
            return json.load(source)
    except (OSError, ValueError) as error:
        raise ImporterError(f"无法读取 {label}，请确认文件存在且是有效的 UTF-8 JSON。") from error


def load_catalog(source):
    sessions = read_json(source / "sessions.json", "sessions.json")
    if (not isinstance(sessions, dict) or sessions.get("success") is not True
            or not isinstance(sessions.get("data"), list)):
        raise ImporterError("sessions.json 缺少有效的会话清单（success 和 data）。")

    files = {}
    try:
        for path in (source / "导出JSON").iterdir():
            if path.is_file() and re.fullmatch(r"[0-9]+\.json", path.name, re.IGNORECASE):
                index = int(path.stem)
                if index in files:
                    raise ImporterError(f"导出JSON 存在重复数字编号 {index}，无法确定对应文件。")
                files[index] = path
    except OSError as error:
        raise ImporterError("无法读取导出JSON目录。") from error

    contacts = {}
    workspaces = set()
    linked_files = set()
    missing = unsupported = 0
    for position, row in enumerate(sessions["data"], start=1):
        if not isinstance(row, dict):
            raise ImporterError(f"sessions.json 第 {position} 条不是有效的会话对象。")
        index = row.get("exportIndex")
        if type(index) is int and index in files:
            linked_files.add(index)
        conversation = row.get("username")
        if (type(row.get("type")) is not int or row["type"] != 0
                or (isinstance(conversation, str) and conversation.endswith("@chatroom"))):
            unsupported += 1
            continue
        account = row.get("selfWxid")
        if (type(index) is not int or index < 0 or not isinstance(account, str)
                or not account.strip() or not isinstance(conversation, str)
                or not conversation.strip() or account == conversation):
            raise ImporterError(f"sessions.json 第 {position} 条缺少有效的编号、我方 ID 或会话 ID。")
        if index not in files:
            missing += 1
            continue
        display = row.get("displayName")
        key = (account, conversation)
        if index in contacts or key in workspaces:
            raise ImporterError(f"sessions.json 存在重复会话或导出编号 {index}。")
        workspaces.add(key)
        contacts[index] = Contact(
            index, account, conversation,
            display if isinstance(display, str) and display.strip() else conversation,
            files[index],
        )

    return Catalog(contacts, len(sessions["data"]), len(files), missing, unsupported,
                   len(files.keys() - linked_files))


def read_messages(contact):
    label = f"编号 {contact.index} 的会话"
    document = read_json(contact.export_file, label)
    header = document.get("chatlab") if isinstance(document, dict) else None
    metadata = document.get("meta") if isinstance(document, dict) else None
    if (not isinstance(header, dict) or header.get("version") != "0.0.2"
            or not isinstance(metadata, dict) or metadata.get("platform") != "wechat"
            or metadata.get("type") != "private"
            or not isinstance(document.get("messages"), list)):
        raise ImporterError(f"{label}须为带有 messages 数组的 ChatLab 0.0.2 微信私聊文件。")

    counts = Counter(kept=0, nonText=0, blankText=0, invalid=0, missingIds=0)
    messages = []
    for row in document["messages"]:
        if not isinstance(row, dict) or type(row.get("type")) is not int:
            counts["invalid"] += 1
            continue
        if row["type"] != 0:
            counts["nonText"] += 1
            continue
        sender, timestamp, content = row.get("sender"), row.get("timestamp"), row.get("content")
        message_id = row.get("platformMessageId")
        if (sender not in (contact.account_id, contact.conversation_id)
                or type(timestamp) is not int or not isinstance(content, str)
                or (message_id is not None and not isinstance(message_id, str))):
            counts["invalid"] += 1
            continue
        if not content.strip():
            counts["blankText"] += 1
            continue
        if not message_id:
            message_id = None
            counts["missingIds"] += 1
        messages.append({"sourceMessageId": message_id, "senderId": sender,
                         "timestamp": timestamp, "text": content})
    counts["kept"] = len(messages)
    return messages, counts


def inspect_catalog(catalog):
    counts = Counter(kept=0, nonText=0, blankText=0, invalid=0, missingIds=0)
    unreadable = empty = 0
    for contact in catalog.contacts.values():
        try:
            messages, stats = read_messages(contact)
        except ImporterError:
            unreadable += 1
            continue
        counts.update(stats)
        empty += not messages
    return {**catalog.counts(), "rejectedFiles": unreadable,
            "emptyContacts": empty, "messages": dict(counts)}


def select_contacts(catalog, indices):
    if not indices:
        raise ImporterError("请至少选择一个联系人。")
    if len(indices) != len(set(indices)):
        raise ImporterError("联系人编号不能重复。")
    try:
        return [catalog.contacts[index] for index in indices]
    except KeyError as error:
        raise ImporterError(f"联系人编号 {error.args[0]} 没有可用的私聊导出。") from error


def summary(contact, limit=15):
    messages, counts = read_messages(contact)
    recent = sorted(messages, key=lambda row: row["timestamp"])[-limit:]
    return {"displayName": contact.display_name, "messages": [
        {"sender": "我" if row["senderId"] == contact.account_id else contact.display_name,
         "timestamp": row["timestamp"], "text": row["text"]} for row in recent
    ], "counts": dict(counts)}


def json_bytes(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


def read_profile_text(path):
    if not path.is_file():
        return ""
    with path.open("r", encoding="utf-8-sig") as handle:
        return handle.read(100_000).strip()


def fit_profile_text(text):
    # Android EditText measures UTF-16 code units.
    return text.encode("utf-16-le")[:8000].decode("utf-16-le", errors="ignore").strip()


def contact_profile(folder):
    def section(prefix):
        matches = sorted(folder.glob(f"{prefix}_*.md"))
        if len(matches) > 1:
            raise ImporterError(f"档案目录中有多个 {prefix} 文件。")
        return read_profile_text(matches[0]) if matches else ""

    language = section("03")
    before_examples, *sample_section = re.split(r"^##\s+二、[^\n]*$", language, maxsplit=1, flags=re.M)
    samples = re.findall(r"```[^\n]*\n(.*?)```", sample_section[0], re.S) if sample_section else []
    memories = "\n".join(
        line.strip() for line in section("02").splitlines()
        if line.strip() and not line.lstrip().startswith(("#", "---"))
    )
    strategy = section("04")
    fields = dict(
        relationship=section("01"), memories=memories, style=before_examples,
        examples="\n\n".join(sample.strip() for sample in samples),
        strategy=strategy,
    )
    return {key: fit_profile_text(value) for key, value in fields.items() if value.strip()}


def personal_profile(root):
    if root is None:
        return {}
    data = read_profile_text(root / "我的资料.md")
    if data:
        sections = re.split(r"^##\s+(可聊的个人信息|说话习惯)\s*$", data, flags=re.M)
        return {("facts" if title == "可聊的个人信息" else "style"): fit_profile_text(text)
                for title, text in zip(sections[1::2], sections[2::2]) if text.strip()}
    guide = read_profile_text(root / "通用特化Agent引导提示词.md")
    style = re.search(r"^### 第二步[^\n]*\n(.*?)(?=^4\.|^###|\Z)", guide, flags=re.M | re.S)
    if style is None:
        return {}
    habits = [line.strip() for line in style[1].splitlines() if re.match(r"\s*(?:[1-3]\. |[-*] )", line)]
    return {"style": fit_profile_text("\n".join(habits))} if habits else {}


def build_package(contacts, destination, profiles_root=None, bindings=None):
    bindings = bindings or {}
    folders = {}
    if profiles_root is not None:
        if not profiles_root.is_dir():
            raise ImporterError("找不到针对化工作区目录。")
        for folder in profiles_root.iterdir():
            if folder.is_dir():
                name = re.sub(r"^\d+_", "", folder.name).strip()
                folders.setdefault(name, []).append(folder)
    if not set(bindings) <= {contact.index for contact in contacts}:
        raise ImporterError("请选中所有绑定了专属档案的联系人。")
    names = Counter(contact.display_name for contact in contacts)
    personal = personal_profile(profiles_root)
    included_profiles = []
    workspaces = []
    total = Counter(kept=0, nonText=0, blankText=0, invalid=0, missingIds=0)
    with zipfile.ZipFile(destination, "w", compression=zipfile.ZIP_DEFLATED) as package:
        for number, contact in enumerate(contacts, start=1):
            messages, counts = read_messages(contact)
            total.update(counts)
            messages_file = f"messages/{number:04d}.jsonl"
            with package.open(messages_file, "w") as output:
                for message in messages:
                    output.write(json_bytes(message) + b"\n")
            row = {"sourceAccountId": contact.account_id, "sourceConversationId": contact.conversation_id,
                   "displayName": contact.display_name, "messagesFile": messages_file}
            candidates = folders.get(contact.display_name, [])
            folder = bindings.get(contact.index)
            if folder is None and candidates:
                if len(candidates) != 1 or names[contact.display_name] != 1:
                    raise ImporterError(f"“{contact.display_name}”有重名，请使用 --profile 编号=目录 绑定。")
                folder = candidates[0]
            if folder is not None:
                if not folder.is_dir():
                    raise ImporterError(f"找不到编号 {contact.index} 的专属档案目录。")
                profile = contact_profile(folder)
                if not profile:
                    raise ImporterError(f"编号 {contact.index} 的档案目录没有可导入的 01–04 文件。")
                row["profile"] = profile
                included_profiles.append(contact.display_name)
            workspaces.append(row)
        manifest = {"schemaVersion": 2 if personal or included_profiles else 1, "workspaces": workspaces}
        if personal:
            manifest["personalProfile"] = personal
        encoded = json_bytes(manifest)
        if len(encoded) > 2 * 1024 * 1024:
            raise ImporterError("档案清单超过大小限制，请分批导出。")
        package.writestr("manifest.json", encoded)
    result = {"workspaces": len(workspaces), "messages": dict(total)}
    if personal or included_profiles:
        result.update(personalProfile=bool(personal), contactProfiles=included_profiles)
    return result


def export_file(source, contacts, output, overwrite=False, profiles_root=None, bindings=None):
    output = output.resolve()
    if not output.name.lower().endswith(PACKAGE_SUFFIX):
        raise ImporterError(f"输出文件名须以 {PACKAGE_SUFFIX} 结尾。")
    if output.is_relative_to(source.resolve()):
        raise ImporterError("请将导入包保存到 WeFlow 源目录以外。")
    profile_dirs = list((bindings or {}).values()) + ([profiles_root] if profiles_root is not None else [])
    if any(output.is_relative_to(folder.resolve()) for folder in profile_dirs):
        raise ImporterError("请将导入包保存到档案源目录以外。")
    if output.exists() and not overwrite:
        raise ImporterError("输出文件已存在，请换一个文件名。")
    with tempfile.TemporaryDirectory(prefix="wxreply-", dir=output.parent) as staging:
        temporary = Path(staging) / "package.zip"
        counts = build_package(contacts, temporary, profiles_root, bindings)
        if overwrite:
            os.replace(temporary, output)
        elif os.name == "nt":
            temporary.rename(output)
        else:
            os.link(temporary, output)
    return counts


def print_json(value):
    print(json.dumps(value, ensure_ascii=False, indent=2))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, default=DEFAULT_SOURCE,
                        help="包含 sessions.json 和导出JSON的目录")
    actions = parser.add_subparsers(dest="action", required=True)
    actions.add_parser("gui", help="在浏览器中打开 Windows 导入工具")
    actions.add_parser("list", help="列出可用联系人及编号")
    actions.add_parser("check", help="仅输出源目录的结构和消息统计")
    preview = actions.add_parser("preview", help="预览一个联系人最近的文本消息")
    preview.add_argument("index", type=int)
    preview.add_argument("--limit", type=int, choices=range(1, 101), default=15, metavar="1–100")
    export = actions.add_parser("export", help="按联系人编号生成导入包")
    export.add_argument("indices", type=int, nargs="+")
    export.add_argument("-o", "--output", type=Path, required=True)
    export.add_argument("--overwrite", action="store_true")
    export.add_argument("--profiles", type=Path, help="Antigravity 针对化工作区根目录")
    export.add_argument("--profile", action="append", default=[], metavar="编号=目录", help="明确绑定重名或昵称不同的联系人")
    args = parser.parse_args(argv)

    try:
        catalog = load_catalog(args.source)
        if args.action == "gui":
            from importer_ui import run
            run(args.source, catalog)
        elif args.action == "list":
            print_json({**catalog.counts(), "contacts": [
                {"index": contact.index, "displayName": contact.display_name}
                for contact in catalog.contacts.values()
            ]})
        elif args.action == "preview":
            contact, = select_contacts(catalog, [args.index])
            print_json(summary(contact, args.limit))
        elif args.action == "check":
            counts = inspect_catalog(catalog)
            print_json(counts)
            return int(bool(counts["rejectedFiles"] or counts["messages"]["invalid"]))
        else:
            selected = select_contacts(catalog, args.indices)
            bindings = {}
            for binding in args.profile:
                index, sep, folder = binding.partition("=")
                if not index.isascii() or not index.isdecimal() or not sep or not folder.strip() or int(index) in bindings:
                    raise ImporterError("--profile 应填唯一的 编号=目录。")
                bindings[int(index)] = Path(folder.strip())
            print_json(export_file(args.source, selected, args.output, args.overwrite, args.profiles, bindings))
    except (ImporterError, UnicodeError) as error:
        print(f"错误：{error if isinstance(error, ImporterError) else '文件包含无法编码的字符。'}",
              file=sys.stderr)
        return 1
    except OSError:
        print("错误：无法创建输出文件或启动本机界面。请检查目录、权限和磁盘空间。", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
