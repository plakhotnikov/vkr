package ru.vkr.rca.telemetry.provider;

public final class K8sProviderTestAccess {
    public static String guess(String pod) {
        return K8sProvider.guessFromPodName(pod);
    }
}
