#!/usr/bin/env python3
"""把 ART 的 `dump-profiles` 文本转成 Baseline Profile 规则（Android 9 的 profman 导出格式）。

用法：
    art_profile_to_rules.py <dump.txt> <rules.txt>

输入是 `adb shell cmd package dump-profiles <pkg>` 写在
`/data/misc/profman/<pkg>-primary.prof.txt` 的文本，形如：

    === reference profile ===
    ProfileInfo:
    base.apk [index=0]
        hot methods:
            void a.b.C.m(int, java.lang.String[])[],
        startup methods:
            void a.b.C.m(int, java.lang.String[])
        post startup methods:
            ...
        classes:
            a.b.C
    base.apk!classes2.dex [index=1]
        ...

输出每行一条规则：方法是 `HSPL包/名/类;->名(参数描述符)返回描述符`，类是 `L包/名/类;`。
类名必须是斜杠分隔（与 dex 描述符一致），写成点号会被 R8 当成找不到的类整条丢弃。

保留全部 startup 方法、hot 方法和 classes；只出现在 post startup 里的方法不要——
它们只在启动之后才跑，交给 JIT 即可，免得规则文件白白变大。
`Foo$-CC` 这类脱糖生成的合成类在 release 里名字对不上，直接跳过。
"""

from __future__ import annotations

import re
import sys

PRIMITIVE_DESCRIPTORS = {
    "void": "V", "boolean": "Z", "byte": "B", "short": "S", "char": "C",
    "int": "I", "long": "J", "float": "F", "double": "D",
}
METHOD = re.compile(r"^(\S+)\s+([\w.$]+)\.([\w$<>-]+)\((.*)\)$")


def strip_inline_cache(line: str) -> str:
    """去掉 hot 方法行尾的内联缓存数据。

    形如 `...(int)[{a:(0,192)}],`。它紧跟在参数表右括号之后（`)[` 不会出现在签名里），
    所以见到 `)[` 就从那里截断；否则只去掉行尾逗号。
    """
    line = line.strip()
    cut = line.find(")[")
    if cut != -1:
        return line[: cut + 1]
    return line.rstrip(",").rstrip()


def descriptor(human_type: str) -> str:
    """`java.lang.String[]` -> `[Ljava/lang/String;`，`int` -> `I`。"""
    human_type = human_type.strip()
    dims = 0
    while human_type.endswith("[]"):
        human_type = human_type[:-2]
        dims += 1
    if human_type in PRIMITIVE_DESCRIPTORS:
        base = PRIMITIVE_DESCRIPTORS[human_type]
    else:
        base = "L" + human_type.replace(".", "/") + ";"
    return "[" * dims + base


def convert(source: str) -> tuple[set[str], set[str]]:
    """返回 (方法规则, 类规则)。"""
    methods: set[str] = set()
    classes: set[str] = set()
    section: str | None = None
    with open(source, encoding="utf-8", errors="replace") as dump:
        for raw in dump:
            stripped = raw.strip()
            if stripped.startswith("hot methods:") or stripped.startswith("startup methods:"):
                section = "keep"
                continue
            if stripped.startswith("post startup methods:"):
                section = "drop"
                continue
            if stripped.startswith("classes:"):
                section = "classes"
                continue
            # 空行、文件头、`base.apk [index=N]` 与 `base.apk!classesN.dex [index=N]` 分卷头
            if not stripped or stripped.startswith("=== ") or stripped == "ProfileInfo:" or (
                stripped.startswith("ProfileInfo: empty")
            ):
                continue
            if re.match(r"^\S.*\[index=\d+\]$", stripped):
                section = None
                continue
            if section == "classes":
                classes.add(stripped)
            elif section == "keep":
                match = METHOD.match(strip_inline_cache(raw))
                if match is None:
                    continue
                return_type, owner, name, params = match.groups()
                arguments = ""
                if params.strip():
                    arguments = "".join(descriptor(p) for p in params.split(","))
                methods.add(f"HSPL{owner.replace('.', '/')};->{name}({arguments}){descriptor(return_type)}")
    return methods, classes


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print(__doc__, file=sys.stderr)
        return 2
    methods, classes = convert(argv[1])
    with open(argv[2], "w", encoding="utf-8") as out:
        out.write("\n".join(sorted(methods)))
        out.write("\n")
        out.write("\n".join(f"L{c.replace('.', '/')};" for c in sorted(classes)))
        out.write("\n")
    print(f"methods={len(methods)} classes={len(classes)}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
