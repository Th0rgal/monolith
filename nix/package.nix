{ lib
, stdenv
, fetchurl
, autoPatchelfHook
, pkg-config
, makeWrapper
, gnutar
, zstd
, clang
, lld
, binutils
, python3
, curl
, coreutils
, android-tools
, libnotify
, wl-clipboard
, xdg-utils
, mpv
, systemdLibs
, systemd
, pipewire
, ffmpeg-headless
, wayland
, libxkbcommon
, freetype
, harfbuzz
, fontconfig
, vulkan-loader
, mesa
, makeFontsConf
, ibm-plex
, lilex
, dejavu_fonts
, fuzzel
, unicode-emoji
, noto-fonts-color-emoji
, lean-ui-src
}:

let
  leanVersion = "4.37.1";
  leanArchiveSpec = {
    x86_64-linux = {
      artifact = "lean-${leanVersion}-linux.tar.zst";
      sha256 = "dd354d8f12414de3ca9c53290c70c38f4272bd6d6c9b659da24fd3438873bea1";
    };
    aarch64-linux = {
      artifact = "lean-${leanVersion}-linux_aarch64.tar.zst";
      sha256 = "58a922df91f3ffb084639f0cacc2cf370716c520a41d26c2a4da7e22fc31078f";
    };
  }.${stdenv.hostPlatform.system}
    or (throw "Unsupported system for Lean ${leanVersion}: ${stdenv.hostPlatform.system}");

  leanToolchain = stdenv.mkDerivation {
    pname = "lean4-bin";
    version = leanVersion;
    src = fetchurl {
      url = "https://github.com/leanprover/lean4/releases/download/v${leanVersion}/${leanArchiveSpec.artifact}";
      inherit (leanArchiveSpec) sha256;
    };
    nativeBuildInputs = [ gnutar zstd autoPatchelfHook ];
    buildInputs = [ stdenv.cc.cc.lib ];
    dontConfigure = true;
    dontBuild = true;
    unpackPhase = ''
      runHook preUnpack
      mkdir -p "$out"
      tar --zstd -xf "$src" --strip-components=1 -C "$out"
      runHook postUnpack
    '';
    installPhase = ''
      runHook preInstall
      test -x "$out/bin/lean"
      test -x "$out/bin/lake"
      runHook postInstall
    '';
  };

  fontsConf = makeFontsConf {
    fontDirectories = [ ibm-plex lilex noto-fonts-color-emoji dejavu_fonts ];
  };

  pythonEnv = python3.withPackages (ps: [ ps.pillow ]);

  relayLocald = stdenv.mkDerivation {
    pname = "relay-locald";
    version = "0.2.0";
    src = ../desktop/daemon;
    nativeBuildInputs = [ makeWrapper ];
    buildInputs = [ pythonEnv curl ];
    dontConfigure = true;
    dontBuild = true;

    doCheck = true;
    checkPhase = ''
      runHook preCheck
      PYTHONPATH=. ${pythonEnv}/bin/python3 -m relay_daemon.server --self-test
      PATH="${lib.makeBinPath [ mpv ffmpeg-headless ]}:$PATH" PYTHONPATH=. ${pythonEnv}/bin/python3 -m unittest discover
      runHook postCheck
    '';

    installPhase = ''
      runHook preInstall
      mkdir -p "$out/lib/relay-locald" "$out/bin"
      cp -R relay_daemon "$out/lib/relay-locald/"
      makeWrapper "${pythonEnv}/bin/python3" "$out/bin/relay-locald" \
        --set RELAY_BADGE_FONT "${dejavu_fonts}/share/fonts/truetype/DejaVuSans-Bold.ttf" \
        --set PYTHONPATH "$out/lib/relay-locald" \
        --prefix PATH : "${lib.makeBinPath [ coreutils curl android-tools libnotify wl-clipboard mpv pipewire ffmpeg-headless ]}" \
        --add-flags "-m relay_daemon.server"
      runHook postInstall
    '';

    meta = {
      description = "Multi-channel sync, stealth-read SQLite, and Mobile SMS outbox daemon for Relay Desktop";
      platforms = lib.platforms.linux;
      mainProgram = "relay-locald";
    };
  };
in
stdenv.mkDerivation {
  pname = "relay-desktop";
  version = "0.2.0";
  src = ../desktop;

  nativeBuildInputs = [ pkg-config makeWrapper clang lld binutils ];
  buildInputs = [
    wayland
    mpv
    systemdLibs
    libxkbcommon
    freetype
    harfbuzz
    fontconfig
    vulkan-loader
  ];

  dontConfigure = true;

  buildPhase = ''
    runHook preBuild
    export HOME="$TMPDIR/home"
    mkdir -p "$HOME" lean/.lake/packages
    cp -R "${lean-ui-src}" lean/.lake/packages/lean-ui
    chmod -R u+w lean/.lake/packages/lean-ui
    export PATH="${clang}/bin:${lld}/bin:${binutils}/bin:${leanToolchain}/bin:$PATH"
    export CC="${clang}/bin/clang"
    export LEAN_CC="${clang}/bin/clang"
    export LEANUI_TEXT_CFLAGS="$(pkg-config --cflags freetype2 harfbuzz)"
    export CPATH="$(pkg-config --cflags-only-I wayland-client xkbcommon freetype2 harfbuzz fontconfig | sed 's/-I//g; s/ /:/g')''${CPATH:+:$CPATH}"
    export LIBRARY_PATH="${leanToolchain}/lib:$(pkg-config --libs-only-L wayland-client xkbcommon freetype2 harfbuzz fontconfig | sed 's/-L//g; s/ /:/g')''${LIBRARY_PATH:+:$LIBRARY_PATH}"
    export LEAN_NUM_THREADS=2
    ${pythonEnv}/bin/python3 render_reactions.py ${noto-fonts-color-emoji}/share/fonts/noto/NotoColorEmoji.ttf reactions.rgba ${unicode-emoji.emoji-test}/share/unicode/emoji/emoji-test.txt
    (cd lean && lake build RelayDesktop RelayDesktopSpec relay-shell && lake env lean MentionTest.lean)
    runHook postBuild
  '';

  doCheck = true;
  checkPhase = ''
    runHook preCheck
    export FONTCONFIG_FILE="${fontsConf}"
    export LD_LIBRARY_PATH="${lib.makeLibraryPath [ vulkan-loader mesa ]}"
    lvp="$(find ${mesa}/share/vulkan -name 'lvp_icd*.json' 2>/dev/null | head -n 1 || true)"
    if [ -n "$lvp" ]; then
      export VK_ICD_FILENAMES="$lvp"
      export LIBGL_ALWAYS_SOFTWARE=1
    fi
    ${relayLocald}/bin/relay-locald --self-test
    export RELAY_REACTIONS="$PWD/reactions.rgba"
    export RELAY_TEST_IMAGE="$PWD/frame.png" RELAY_TEST_VIDEO="$PWD/clip.mp4"
    ${ffmpeg-headless}/bin/ffmpeg -loglevel error -f lavfi -i testsrc2=size=320x240:duration=2 -c:v mpeg4 "$RELAY_TEST_VIDEO"
    ${ffmpeg-headless}/bin/ffmpeg -loglevel error -i "$RELAY_TEST_VIDEO" -frames:v 1 "$RELAY_TEST_IMAGE"
    lean/.lake/build/bin/relay-shell --self-test
    ${pythonEnv}/bin/python3 test_startup.py lean/.lake/build/bin/relay-shell
    runHook postCheck
  '';

  installPhase = ''
    runHook preInstall
    mkdir -p "$out/bin" "$out/share/applications" "$out/share/icons/hicolor/scalable/apps"
    ln -s "${relayLocald}/bin/relay-locald" "$out/bin/relay-locald"
    install -Dm0644 reactions.rgba "$out/share/relay/reactions.rgba"
    cp -r favorites "$out/share/relay/"
    install -Dm0755 lean/.lake/build/bin/relay-shell "$out/bin/.relay-shell-unwrapped"
    makeWrapper "$out/bin/.relay-shell-unwrapped" "$out/bin/relay-shell" \
      --prefix PATH : "${lib.makeBinPath [ xdg-utils wl-clipboard systemd fuzzel ]}" \
      --prefix LD_LIBRARY_PATH : "${lib.makeLibraryPath [ vulkan-loader ]}" \
      --set RELAY_REACTIONS "$out/share/relay/reactions.rgba" \
      --set-default FONTCONFIG_FILE "${fontsConf}" \
      --set-default RELAY_LOCALD_BIN "${relayLocald}/bin/relay-locald"
    ln -s "$out/bin/relay-shell" "$out/bin/relay"

    cat > "$out/share/icons/hicolor/scalable/apps/relay.svg" <<'SVG'
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024" width="1024" height="1024">
  <defs>
    <radialGradient id="frontBubble" cx="40%" cy="32%" r="74%">
      <stop offset="0%" stop-color="#F5F5F3"/>
      <stop offset="68%" stop-color="#D7D7D3"/>
      <stop offset="100%" stop-color="#BDBDB8"/>
    </radialGradient>
    <linearGradient id="backBubble" x1="0%" y1="0%" x2="100%" y2="100%">
      <stop offset="0%" stop-color="#6E6F6B"/>
      <stop offset="100%" stop-color="#4A4B48"/>
    </linearGradient>
  </defs>
  <rect width="1024" height="1024" rx="228" fill="#000000"/>
  <rect x="336" y="232" width="496" height="392" rx="112" fill="url(#backBubble)"/>
  <path d="M 296 340 H 652 C 714 340 764 390 764 452 V 620 C 764 682 714 732 652 732 H 348 L 216 798 C 201 805 186 793 190 777 L 222 668 C 198 646 184 614 184 578 V 452 C 184 390 234 340 296 340 Z"
        fill="url(#frontBubble)"/>
  <ellipse cx="408" cy="408" rx="146" ry="38" fill="#FFFFFF" opacity="0.16" transform="rotate(-6 408 408)"/>
  <rect x="292" y="454" width="364" height="44" rx="22" fill="#000000"/>
  <rect x="292" y="532" width="364" height="44" rx="22" fill="#000000"/>
  <rect x="292" y="610" width="236" height="44" rx="22" fill="#000000"/>
</svg>
SVG

    cat > "$out/share/applications/relay.desktop" <<'DESKTOP'
[Desktop Entry]
Name=Relay
Comment=Unified Stealth-Read Messaging Inbox (WhatsApp, Signal, Telegram & Mobile SMS)
Exec=relay
Icon=relay
Terminal=false
Type=Application
Categories=Network;InstantMessaging;Chat;
StartupWMClass=relay
DESKTOP
    runHook postInstall
  '';

  passthru = {
    relay-locald = relayLocald;
  };

  meta = {
    description = "Zero-GTK native Wayland + Vulkan 1.3 multi-channel messaging inbox for Relay (LeanUI.Kit)";
    platforms = lib.platforms.linux;
    mainProgram = "relay";
  };
}
