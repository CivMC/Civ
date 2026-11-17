package net.civmc.zorweth.electricity;

import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.math.BlockVector3;
import net.civmc.zorweth.electricity.data.ElectricGenerator;
import org.jetbrains.annotations.NotNull;
import java.util.function.Supplier;

public record GeneratorDefinition(@NotNull String name, @NotNull Clipboard clipboard,
                                  @NotNull BlockVector3 offset, Supplier<? extends ElectricGenerator> supplier) {
}
