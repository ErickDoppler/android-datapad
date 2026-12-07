# Zork I generator

`app/src/main/assets/runner/Examples/Games/ZorkI.java` is generated. Change the
engine here, not there, and build it again.

- `zork-engine.java` — the Z-machine (version 3) in Micro Java, with
  `/*LICENCE*/` and `/*STORY*/` marking where the generator writes.
- `make-zork.py` — puts the licence and the story file into the engine.

The story file is not kept here. Take `COMPILED/zork1.z3` and `LICENSE` from
<https://github.com/historicalsource/zork1>.

    SHA-256 of zork1.z3: \37084966477dff679282de42974b2077156b1bd68fad92a65d4ea94d8eb64d79

Then, from the repository root, with the two downloads in any other folder:

    python zork/make-zork.py zork/zork-engine.java path/to/zork1.z3 path/to/LICENSE app/src/main/assets/runner/Examples/Games/ZorkI.java
