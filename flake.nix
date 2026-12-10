{
  description = "Monolith & Relay — Zero-GTK LeanUI.Kit Desktop + Android Unified Stealth-Read Messaging Inbox (WhatsApp, Signal, Telegram, Mobile SMS)";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    lean-ui = {
      url = "github:Th0rgal/lean-ui/968b8ee7057597b8c81ac91121801a3e99f241b7";
      inputs.nixpkgs.follows = "nixpkgs";
    };
  };

  outputs = { self, nixpkgs, lean-ui }:
    let
      systems = [ "aarch64-linux" "x86_64-linux" ];
      forAllSystems = nixpkgs.lib.genAttrs systems;
    in
    {
      packages = forAllSystems (system:
        let
          pkgs = import nixpkgs { inherit system; };
          relay-desktop = pkgs.callPackage ./nix/package.nix {
            lean-ui-src = lean-ui;
          };
        in
        {
          inherit relay-desktop;
          relay = relay-desktop;
          relay-shell = relay-desktop;
          relay-locald = relay-desktop.passthru.relay-locald;
          default = relay-desktop;
        }
      );

      overlays.default = final: _prev: {
        relay-desktop = self.packages.${final.stdenv.hostPlatform.system}.relay-desktop;
        relay = final.relay-desktop;
        relay-locald = final.relay-desktop.passthru.relay-locald;
      };

      homeManagerModules.default = import ./nix/hm-module.nix;
    };
}
