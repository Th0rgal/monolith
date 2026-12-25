import Lake
open System Lake DSL

package «RelayDesktop» where
  leanOptions := #[⟨`autoImplicit, false⟩, ⟨`warningAsError, true⟩]
  moreLinkArgs := #[
    "-lwayland-client",
    "-lxkbcommon",
    "-lfreetype",
    "-lharfbuzz",
    "-lfontconfig",
    "-lmpv",
    "-lsystemd",
    "-ldl"
  ]

require «lean-ui» from ".lake/packages/lean-ui/lean"

extern_lib librelay_ipc_c pkg := do
  let cDir := pkg.dir / ".." / "c"
  let leanIncludeDir ← getLeanIncludeDir
  let cc := (← IO.getEnv "LEAN_CC").getD "cc"
  let oFile ← buildO
    (pkg.buildDir / "c" / "relay_ipc.o")
    (← inputTextFile <| cDir / "relay_ipc.c")
    #["-I", leanIncludeDir.toString]
    #["-std=gnu11", "-O2", "-Wall", "-Wextra", "-Werror", "-fPIC"]
    cc
  let player ← buildO (pkg.buildDir / "c" / "relay_player.o")
    (← inputTextFile <| cDir / "relay_player.c") #["-I", leanIncludeDir.toString]
    #["-std=gnu11", "-O2", "-Wall", "-Wextra", "-Werror", "-fPIC"] cc
  buildStaticLib (pkg.staticLibDir / nameToStaticLib "relay_ipc_c") #[oFile, player]

@[default_target]
lean_lib «RelayDesktop» where
  roots := #[`RelayDesktop]
  precompileModules := false

lean_lib «RelayDesktopSpec» where
  roots := #[`RelayDesktop.Spec]
  precompileModules := false

lean_exe «relay-shell» where
  root := `RelayDesktop.Main
  supportInterpreter := false
