package dev.linoid.core;

import java.nio.file.Files;
import java.nio.file.Path;

public class Extract {
    public static void main(String[] args) throws Exception {
        RootImage.install(Files.newInputStream(Path.of(args[0])), Path.of(args[1]));
    }
}
