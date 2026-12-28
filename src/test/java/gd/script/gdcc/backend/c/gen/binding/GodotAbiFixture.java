package gd.script.gdcc.backend.c.gen.binding;

import gd.script.gdcc.enums.GodotVersion;
import gd.script.gdcc.gdextension.ExtensionAPI;
import gd.script.gdcc.gdextension.ExtensionApiLoader;

import java.io.IOException;
import java.nio.file.Path;

public final class GodotAbiFixture {
    private GodotAbiFixture() {
    }

    public static void generate(GodotVersion version, Path directory) throws IOException {
        GodotBindingTool.generateAbiSupport(ExtensionApiLoader.loadVersion(version), directory);
    }

    public static void generateDesktopOnly(GodotVersion version, Path directory) throws IOException {
        GodotBindingTool.generateAbiSupport(singlePrecisionApi(version, false, false), directory);
    }

    static ExtensionAPI singlePrecisionApi(GodotVersion version, boolean includeWebSizes, boolean includeWebOffsets)
            throws IOException {
        var baseApi = ExtensionApiLoader.loadVersion(version);
        return new ExtensionAPI(
                baseApi.header(),
                baseApi.builtinClassSizes().stream()
                        .filter(sizes -> sizes.buildConfiguration().equals("float_64")
                                || includeWebSizes && sizes.buildConfiguration().equals("float_32"))
                        .toList(),
                baseApi.builtinClassMemberOffsets().stream()
                        .filter(offsets -> offsets.buildConfiguration().equals("float_64")
                                || includeWebOffsets && offsets.buildConfiguration().equals("float_32"))
                        .toList(),
                baseApi.globalConstants(),
                baseApi.globalEnums(),
                baseApi.utilityFunctions(),
                baseApi.builtinClasses(),
                baseApi.classes(),
                baseApi.singletons(),
                baseApi.nativeStructures()
        );
    }
}
