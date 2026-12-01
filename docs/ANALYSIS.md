# Function analysis of the game's executables

The lift (`tools/lift_arkham.py`) needs to know where the functions of each x86 image start. That knowledge
comes from a one-time analysis of your own copy of the game, written to `analysis/` (and `game_pc/` for the
inputs it needs). Both folders are derived from the game and stay out of the repository.

Tools: the pcrecomp copy in `ext/x86-recomp-lifter/reference/pcrecomp/tools` (MIT), Python with `requirements.txt`.
Paths below are relative to the repository root; `T=ext/x86-recomp-lifter/reference/pcrecomp/tools`.

## 1. Inputs

- **BatmanAC.exe, unpacked.** The Steam executable is SteamStub-encrypted. Unpack your own copy with
  [Steamless](https://github.com/atom0s/Steamless) and save the result as `game_pc/BatmanAC.unpacked.exe`
  (or point `ARKHAM_UNPACKED_EXE` / `unpacked_exe` in `local.json` at it).
- **PhysX, APEX and the CUDA runtime, rebased.** These DLLs all prefer the same base, and a lifted DLL has to
  sit where it was lifted:

  ```powershell
  python tools/rebase_dlls.py          # game_pc/physx/*.dll, each at its base from config/modules.json
  ```

- **The VC++ 2008 runtime** (`msvcr90.dll`, `msvcp90.dll`) is read from WinSxS, and `nvtt.dll` from the game's
  `Binaries/Win32`.

## 2. BatmanAC.exe

```powershell
$E = "game_pc/BatmanAC.unpacked.exe"
python $T/pe/pe_analyze.py $E --json analysis/pe_analysis.json
python $T/cpp/rtti.py $E -o analysis/rtti.json
python $T/cpp/vtable_scan.py $E -o analysis/vtables.json
python $T/disasm/disasm32.py $E -o analysis/functions.json > analysis/disasm32.log
python ext/x86-recomp-lifter/tools/augment_catalog.py $E analysis/functions.json analysis/vtables.json -o analysis/functions_aug.json
python ext/x86-recomp-lifter/tools/gap_seeds.py $E analysis/functions_aug.json -o analysis/seeds_gaps.json
```

`disasm32.py` takes about an hour on one core and peaks at about 6.3 GB of memory. `augment_catalog.py` adds
vtable slot targets that look like real function starts; `gap_seeds.py` seeds function starts in code no scan
reached (int3/nop padding followed by decodable code).

Any other `analysis/seeds_*.json` (a JSON list of addresses) is passed to the lift as extra starts too. Starts
the analysis misses show up at run time as unresolved dispatch targets in `userdata/arkham.log`; add them to a
seeds file and lift again.

## 3. The DLLs

```powershell
foreach ($n in "msvcr90", "msvcp90") {
    $dll = "<vc90 folder>/$n.dll"
    python $T/pe/pe_analyze.py $dll --json analysis/crt/${n}_pe.json
    python $T/disasm/disasm32.py $dll -o analysis/crt/${n}_functions.json > analysis/crt/${n}_disasm32.log
}
python $T/disasm/disasm32.py "<game>/Binaries/Win32/nvtt.dll" -o analysis/crt/nvtt_functions.json > analysis/crt/nvtt_disasm32.log
foreach ($dll in Get-ChildItem game_pc/physx/*.dll) {
    $n = $dll.BaseName
    python $T/disasm/disasm32.py $dll -o analysis/physx/${n}_functions.json > analysis/physx/${n}_disasm32.log
}
```

## 4. Catalogs for the lift

```powershell
python tools/make_config.py      # config/modules.json and config/inputs.json (only after a game update)
python tools/make_catalogs.py    # config/<module>.functions.json from analysis/
python tools/lift_arkham.py      # generated/: the C the APK build compiles
```

The tracked `config/*.json` hold the hashes of the GOTY Steam release the port was made with, and
`lift_arkham.py` refuses files that differ. `make_config.py` records the hashes of the files it finds, so run it
only on purpose (a game update), and expect the lift to differ from the one the port was tested with.
