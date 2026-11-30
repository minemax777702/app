"""Conservative member-level scoping for explicitly reviewed Kotlin methods.

A file is narrowed only if removing mapped class members leaves identical
source outside them. This is deliberately not a general Kotlin parser.
Unknown declarations, imports, overloads and structural changes fail closed.
"""
import re

_TOKEN = re.compile(r'"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\'|//[^\n]*|/\*[\s\S]*?\*/')
_MEMBER = re.compile(r"^ {4}(?:(?:private|internal|public|protected|suspend|inline|final|override|lateinit)\s+)*(?:fun\s+([A-Za-z_]\w*)\s*\(|(?:val|var)\s+([A-Za-z_]\w*)\b)")
_PEER = re.compile(r"^\s*(?:@|(?:(?:private|internal|public|protected|suspend|inline|final|override|lateinit|open|abstract|const|operator|infix|tailrec|data|sealed|enum|value|companion)\s+)*(?:fun|val|var|class|object|interface|init|constructor|typealias)\b)")


def partition(source, names):
    # Mask literals/comments before counting braces. Preserve offsets and newlines.
    # Nested block comments and unusual Kotlin syntax are intentionally rejected.
    literal_lines = set()
    def mask(match):
        token = match.group()
        if token.startswith("/*") and "/*" in token[2:]:
            raise ValueError("Nested comment")
        if "\n" in token:
            first = source.count("\n", 0, match.start())
            literal_lines.update(range(first, first + token.count("\n") + 1))
        return re.sub(r"[^\n]", " ", token)
    masked = _TOKEN.sub(mask, source)
    if re.search(r'["\']|/\*|\*/', masked):
        return None
    lines = source.splitlines(keepends=True)
    clean = masked.splitlines(keepends=True)
    if len(lines) != len(clean):
        return None
    depth = 0
    levels = []
    for line in clean:
        levels.append(depth)
        depth += line.count("{") - line.count("}")
        if depth < 0:
            return None
    if depth != 0:
        return None
    ranges = []
    methods = {}
    for i, line in enumerate(clean):
        if levels[i] != 1:
            continue
        match = _MEMBER.match(line)
        if not match:
            continue
        name = match.group(1) or match.group(2)
        if name not in names:
            continue
        if name in methods:
            return None
        end = i + 1
        while end < len(clean):
            # Treat even comments/annotations at member indentation as a
            # boundary. Changes to those must not be hidden by this method.
            original = lines[end]
            if levels[end] <= 1 and original.strip() and (
                    len(original) - len(original.lstrip(" ")) <= 4 or _PEER.match(clean[end])):
                break
            end += 1
        while end > i + 1 and not lines[end - 1].strip():
            end -= 1
        start = i
        methods[name] = "".join(lines[i:end]).rstrip()
        ranges.append((start, end))
    removed = {i for start, end in ranges for i in range(start, end)}
    # Ignore only blank lines outside string/comment tokens. Adding a method
    # may introduce a separator; changing a multiline literal must not pass.
    remaining = [line for i, line in enumerate(lines)
                 if i not in removed and (line.strip() or i in literal_lines)]
    return "".join(remaining), methods


def changed_members(before, after, names):
    try:
        old = partition(before, names)
        new = partition(after, names)
    except ValueError:
        return None
    if old is None or new is None or old[0] != new[0]:
        return None
    changed = {name for name in old[1].keys() | new[1].keys()
               if old[1].get(name) != new[1].get(name)}
    return changed or None
