package me.ddggdd135.slimeae.integrations.networks;

import com.ytdd9527.networksexpansion.implementation.machines.unit.NetworksDrawer;
import io.github.sefiraat.networks.network.NetworkRoot;
import io.github.sefiraat.networks.network.stackcaches.BarrelIdentity;
import java.util.*;
import me.ddggdd135.slimeae.api.items.StorageCollection;
import me.ddggdd135.slimeae.integrations.networksexpansion.DrawerStorage;
import me.ddggdd135.slimeae.utils.ItemUtils;
import org.bukkit.Location;
import org.bukkit.block.Block;

public class NetworksStorage extends StorageCollection {
    private final NetworkRoot networkRoot;

    public NetworksStorage(NetworkRoot networkRoot) {
        this.networkRoot = networkRoot;

        Set<Location> barrels = new HashSet<>();
        // Networks 在網路尚未掃描完成或正在刷新時，這些 getter 可能回傳 null，必須容錯
        Set<BarrelIdentity> inputBarrels = networkRoot.getInputAbleBarrels();
        if (inputBarrels != null) {
            for (BarrelIdentity barrelIdentity : inputBarrels) {
                if (barrelIdentity != null && barrelIdentity.getLocation() != null) {
                    barrels.add(barrelIdentity.getLocation());
                }
            }
        }

        Set<BarrelIdentity> outputBarrels = networkRoot.getOutputAbleBarrels();
        if (outputBarrels != null) {
            for (BarrelIdentity barrelIdentity : outputBarrels) {
                if (barrelIdentity != null && barrelIdentity.getLocation() != null) {
                    barrels.add(barrelIdentity.getLocation());
                }
            }
        }

        for (Location location : barrels) {
            addStorage(ItemUtils.getStorage(location.getBlock(), true));
        }

        Set<Location> drawers = new HashSet<>();

        var inputDrawers = networkRoot.getInputAbleCargoStorageUnitDatas();
        if (inputDrawers != null) drawers.addAll(inputDrawers.values());
        var outputDrawers = networkRoot.getOutputAbleCargoStorageUnitDatas();
        if (outputDrawers != null) drawers.addAll(outputDrawers.values());

        for (Location location : drawers) {
            if (NetworksDrawer.getStorageData(location) == null) continue;
            Block block = location.getBlock();
            addStorage(new DrawerStorage(block));
        }
    }

    public NetworkRoot getNetworkRoot() {
        return networkRoot;
    }
}
