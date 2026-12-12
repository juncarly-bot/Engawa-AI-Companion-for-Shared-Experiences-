package dev.muse.plus;

import java.util.List;

final class ModelCatalog {
    record FileSpec(String url, long size, String sha256) {}
    record Model(String id, String label, FileSpec weights, FileSpec projection) {}

    static final String DEFAULT = "4B";
    static final List<Model> MODELS = List.of(
            qwen("4B", "e87f176479d0855a907a41277aca2f8ee7a09523",
                    2740937888L, "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
                    672423616L, "cd88edcf8d031894960bb0c9c5b9b7e1fea6ebee02b9f7ce925a00d12891f864"),
            qwen("2B", "f6d5376be1edb4d416d56da11e5397a961aca8ae",
                    1280835840L, "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223",
                    668227264L, "7035e9cb8d7c6a9681d07eef9a364783e86ea4cd73faab2eabb4f43a101830c7"),
            qwen("0.8B", "6ab461498e2023f6e3c1baea90a8f0fe38ab64d0",
                    532517120L, "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517",
                    204987232L, "56e4c6cfe73b0c82e3e82bc518d7591997e61d81f723fc41a586f4fa69ea2453"));

    private static Model qwen(String size, String revision, long weights, String weightHash,
                              long projection, String projectionHash) {
        String model = "Qwen3.5-" + size;
        String base = "https://huggingface.co/unsloth/" + model + "-GGUF/resolve/" + revision + "/";
        return new Model(size, model + " Q4_K_M",
                new FileSpec(base + model + "-Q4_K_M.gguf", weights, weightHash),
                new FileSpec(base + "mmproj-F16.gguf", projection, projectionHash));
    }

    static Model find(String id) {
        return MODELS.stream().filter(model -> model.id().equals(id)).findFirst().orElse(null);
    }
}
