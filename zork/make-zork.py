"""Puts the licence and the story file into the engine: engine, story, licence, output."""
import sys

engine, story, licence, out = sys.argv[1:5]
text = open(engine, encoding="utf-8").read().replace("\r\n", "\n")
notice = open(licence, encoding="utf-8").read().replace("\r\n", "\n").strip()
data = open(story, "rb").read().hex()
rows = ",\n".join('        "%s"' % data[i:i + 120] for i in range(0, len(data), 120))
comment = "\n".join(("// " + line).rstrip() for line in notice.split("\n"))
block = "// The story file, in hexadecimal.\nclass Story {\n    static final String[] DATA = {\n%s\n    };\n}\n" % rows
assert text.count("/*LICENCE*/") == 1 and text.count("/*STORY*/") == 1
text = text.replace("/*LICENCE*/", comment).replace("/*STORY*/\n", block)
open(out, "w", encoding="utf-8", newline="\n").write(text)
print(len(text), "characters")
