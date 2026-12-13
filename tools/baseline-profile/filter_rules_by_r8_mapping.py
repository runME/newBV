#!/usr/bin/env python3
"""用 R8 的 mapping 过滤 Baseline Profile 规则，只留 release 里真实存在的。

规则是在未混淆的 debug 包上录的（原始类名、方法签名）。release 构建会内联、裁剪，
被内联的方法在 mapping 里没有独立条目，也不需要规则；debug 独有的东西（LeakCanary 等）
在 mapping 里根本没有这个类。逐条对过再提交，规则文件小得多，也不会随 debug 依赖变化。

用法：
    filter_rules_by_r8_mapping.py <rules.txt> <mapping.txt> <out.txt>

mapping.txt 取自同源码的混淆构建：
`app/build/outputs/mapping/preview/mapping.txt`（`./gradlew assemblePreview` 之后）。
R8 9 的 mapping 里每个方法行都带行号区间；名字带类名前缀的是被内联进来的别的类的帧，
不算这个类真正产出的方法。
"""

from __future__ import annotations

import re
import sys

PRIMITIVE_NAMES = {
    "V": "void", "Z": "boolean", "B": "byte", "S": "short", "C": "char",
    "I": "int", "J": "long", "F": "float", "D": "double",
}
CLASS_LINE = re.compile(r"^(\S+) -> (\S+):\s*$")
METHOD_LINE = re.compile(r"^    (?:(\d+:\d+:)?)(\S+) ([^\s(]+)\(([^)]*)\)(?::\d+:\d+)? -> (.+)$")
RULE_METHOD = re.compile(r"^HSPL(\S+?);->([^\s(]+)\(([^)]*)\)(\S+)$")
RULE_CLASS = re.compile(r"^L(\S+?);$")
ARGUMENT_DESCRIPTOR = re.compile(r"\[*[ZBCSIJFD]|L[^;]+;")


def descriptor_to_name(descriptor: str) -> str:
    """`Ljava/lang/String;` -> `java.lang.String`，`[I` -> `int[]`。"""
    dims = 0
    while descriptor.startswith("["):
        descriptor = descriptor[1:]
        dims += 1
    if descriptor in PRIMITIVE_NAMES:
        name = PRIMITIVE_NAMES[descriptor]
    elif descriptor.startswith("L") and descriptor.endswith(";"):
        name = descriptor[1:-1].replace("/", ".")
    else:
        raise ValueError(descriptor)
    return name + "[]" * dims


def load_mapping(path: str) -> tuple[set[str], dict[str, set[str]]]:
    classes: set[str] = set()
    methods: dict[str, set[str]] = {}
    current: str | None = None
    with open(path, encoding="utf-8", errors="replace") as mapping:
        for line in mapping:
            if line.startswith("#"):
                continue
            if not line.startswith(" "):
                match = CLASS_LINE.match(line.rstrip("\n"))
                current = match.group(1) if match else None
                if current is not None:
                    classes.add(current)
                    methods.setdefault(current, set())
                continue
            if current is None:
                continue
            match = METHOD_LINE.match(line.rstrip("\n"))
            if match is None:
                continue
            return_type, name, params = match.group(2), match.group(3), match.group(4)
            if "." in name:
                continue  # 带类名前缀 = 被内联进来的别的方法
            param_list = ",".join(p.strip() for p in params.split(",")) if params else ""
            methods[current].add(f"{return_type} {name}({param_list})")
    return classes, methods


def main(argv: list[str]) -> int:
    if len(argv) != 4:
        print(__doc__, file=sys.stderr)
        return 2
    classes, methods = load_mapping(argv[2])
    kept: list[str] = []
    dropped = 0
    with open(argv[1], encoding="utf-8") as rules:
        for line in rules:
            rule = line.rstrip("\n")
            method = RULE_METHOD.match(rule)
            if method is not None:
                owner = method.group(1).replace("/", ".")
                try:
                    arguments = ",".join(
                        descriptor_to_name(a) for a in ARGUMENT_DESCRIPTOR.findall(method.group(3))
                    )
                    signature = f"{descriptor_to_name(method.group(4))} {method.group(2)}({arguments})"
                except ValueError:
                    dropped += 1
                    continue
                if signature in methods.get(owner, ()):
                    kept.append(rule)
                else:
                    dropped += 1
                continue
            klass = RULE_CLASS.match(rule)
            if klass is not None and klass.group(1).replace("/", ".") in classes:
                kept.append(rule)
            else:
                dropped += 1
    with open(argv[3], "w", encoding="utf-8") as out:
        out.write("\n".join(kept) + "\n")
    print(f"kept={len(kept)} dropped={dropped}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
