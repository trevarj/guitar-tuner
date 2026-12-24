{
  description = "LavaTuner Android development environment";
  inputs.nixpkgs.url = "github:NixOS/nixpkgs/23bf3288d87fd6d46b0f2ef6e7050b770839f5d6";

  outputs = { nixpkgs, ... }:
    let
      system = "x86_64-linux";
      pkgs = import nixpkgs {
        inherit system;
        config = { allowUnfree = true; android_sdk.accept_license = true; };
      };
      sdk = (pkgs.androidenv.composeAndroidPackages {
        platformVersions = [ "35" ];
        buildToolsVersions = [ "35.0.0" ];
        includeEmulator = false;
      }).androidsdk;
      android = "${sdk}/libexec/android-sdk";
    in {
      devShells.${system}.default = pkgs.mkShell {
        packages = [ pkgs.jdk17 sdk ];
        JAVA_HOME = pkgs.jdk17.home;
        ANDROID_HOME = android;
        ANDROID_SDK_ROOT = android;
        GRADLE_OPTS = "-Dorg.gradle.project.android.aapt2FromMavenOverride=${android}/build-tools/35.0.0/aapt2";
      };
    };
}
