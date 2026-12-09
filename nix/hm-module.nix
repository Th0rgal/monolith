{ config, lib, pkgs, ... }:

let
  cfg = config.programs.relay;
in
{
  options.programs.relay = {
    enable = lib.mkEnableOption "Relay unified stealth-read desktop messaging app (LeanUI.Kit)";

    package = lib.mkOption {
      type = lib.types.nullOr lib.types.package;
      default = pkgs.relay-desktop or null;
      description = "Relay Desktop package (`relay`, `relay-shell`, `relay-locald`).";
    };

    gatewayUrl = lib.mkOption {
      type = lib.types.str;
      default = "https://memory.thomas.md";
      description = "Spark Gateway base URL for WhatsApp, Signal, Telegram, and store-and-forward Mobile SMS.";
    };

    mobilePeers = lib.mkOption {
      type = lib.types.listOf lib.types.str;
      default = [ "http://127.0.0.1:8766" "http://10.88.50.11:8766" ];
      description = "Direct WireGuard mesh / ADB peer endpoints for Razr Mobile SMS (`RelayMobilePeerServer`).";
    };
  };

  config = lib.mkIf cfg.enable {
    home.packages = lib.optional (cfg.package != null) cfg.package;
    home.sessionVariables = {
      RELAY_GATEWAY_URL = lib.mkDefault cfg.gatewayUrl;
      RELAY_MOBILE_PEERS = lib.mkDefault (lib.concatStringsSep "," cfg.mobilePeers);
    };
  };
}
