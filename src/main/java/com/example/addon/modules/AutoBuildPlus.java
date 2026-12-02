package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.world.SchematicWorldHandler;
import fi.dy.masa.litematica.world.WorldSchematic;
import meteordevelopment.meteorclient.events.game.GameJoinedEvent;
import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.StairsBlock;
import net.minecraft.block.entity.BarrelBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.block.enums.BedPart;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.state.property.Properties;
import net.minecraft.state.property.Property;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Auto Build Plus
 *  1. Thieu vat pham -> tu tim ruong/barrel/shulker gan do lay.
 *  2. Xay tung tang, xong tang moi len tang tren.
 *  3. Tu tim duong (Baritone) toi cho dang xay.
 *  4. Block xay sai -> tu dung cup dap roi dat lai.
 *  5. Co watchdog chong ket, chong chet (mau thap), reset khi vao lai server -> treo may duoc.
 * Dung: load schematic, chon placement trong Litematica, bat module.
 */
public class AutoBuildPlus extends Module {
    public enum PlaceMode { Rotate, ProtocolV2, Normal }

    private enum State { BUILD, TO_CHEST, OPEN_CHEST, TAKE }

    private record ChestInfo(long time, Set<Item> items) {}

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgMat = settings.createGroup("Materials");
    private final SettingGroup sgSafe = settings.createGroup("AFK / Safety");
    private final SettingGroup sgPlace = settings.createGroup("Placing");

    // ---- General ----
    private final Setting<Integer> range = sgGeneral.add(new IntSetting.Builder()
        .name("range").description("Tam dat/dap block.").defaultValue(4).range(1, 6).sliderMax(6).build());
    private final Setting<Integer> blocksPerTick = sgGeneral.add(new IntSetting.Builder()
        .name("blocks-per-tick").defaultValue(1).range(1, 8).sliderMax(8).build());
    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay").description("So tick giua moi lan hanh dong.").defaultValue(1).range(0, 20).sliderMax(20).build());
    private final Setting<Integer> scanInterval = sgGeneral.add(new IntSetting.Builder()
        .name("scan-interval").description("So tick giua moi lan quet lai tang.").defaultValue(10).range(1, 100).sliderMax(60).build());
    private final Setting<Integer> startLayer = sgGeneral.add(new IntSetting.Builder()
        .name("start-layer").description("Bat dau tu tang thu may (0 = tang thap nhat). Dung de lam tiep.").defaultValue(0).min(0).sliderMax(100).build());
    private final Setting<Boolean> autoWalk = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-walk").description("Tu di toi cho can xay (Baritone).").defaultValue(true).build());
    private final Setting<Boolean> requireSupport = sgGeneral.add(new BoolSetting.Builder()
        .name("require-support").description("Chi dat khi co block ke ben de tua.").defaultValue(true).build());
    private final Setting<Boolean> fixWrong = sgGeneral.add(new BoolSetting.Builder()
        .name("fix-wrong-blocks").description("Block sai loai trong tang hien tai -> dung cup dap roi dat lai.").defaultValue(true).build());

    // ---- Materials ----
    private final Setting<Boolean> autoRestock = sgMat.add(new BoolSetting.Builder()
        .name("auto-restock").description("Het vat lieu thi tu tim ruong lay.").defaultValue(true).build());
    private final Setting<Integer> chestRadius = sgMat.add(new IntSetting.Builder()
        .name("chest-radius").description("Ban kinh tim ruong quanh ban.").defaultValue(48).range(8, 128).sliderMax(96).build());
    private final Setting<Integer> chestRefresh = sgMat.add(new IntSetting.Builder()
        .name("chest-refresh-seconds").description("Sau bao lau thi mo lai ruong da kiem tra.").defaultValue(300).range(10, 3600).sliderMax(900).build());
    private final Setting<Integer> takePerClick = sgMat.add(new IntSetting.Builder()
        .name("take-per-tick").defaultValue(1).range(1, 4).sliderMax(4).build());
    private final Setting<Boolean> stopWhenOut = sgMat.add(new BoolSetting.Builder()
        .name("stop-when-out").description("Het vat lieu o moi ruong thi tat module (tat = cho 1 phut roi thu lai).").defaultValue(true).build());
    private final Setting<Boolean> creativePick = sgMat.add(new BoolSetting.Builder()
        .name("creative-pick").description("Creative: tu lay block vao hotbar.").defaultValue(false).build());

    // ---- AFK / Safety ----
    private final Setting<Integer> minHealth = sgSafe.add(new IntSetting.Builder()
        .name("min-health").description("Mau thap hon muc nay thi dung lai cho hoi.").defaultValue(8).range(0, 20).sliderMax(20).build());
    private final Setting<Integer> stuckSeconds = sgSafe.add(new IntSetting.Builder()
        .name("stuck-seconds").description("Dung yen bao lau thi coi la ket va tu khoi phuc.").defaultValue(30).range(5, 300).sliderMax(120).build());
    private final Setting<Integer> maxRecoveries = sgSafe.add(new IntSetting.Builder()
        .name("max-recoveries").description("Khoi phuc that bai lien tiep bao nhieu lan thi tat module.").defaultValue(5).range(1, 30).sliderMax(15).build());

    // ---- Placing ----
    private final Setting<PlaceMode> placeMode = sgPlace.add(new EnumSetting.Builder<PlaceMode>()
        .name("place-mode")
        .description("Rotate: xoay theo huong block (moi server). ProtocolV2: Easy Place (can Carpet/plugin Paper). Normal: dat thang.")
        .defaultValue(PlaceMode.Rotate).build());

    // ---- State ----
    private State state = State.BUILD;
    private int currentY = Integer.MIN_VALUE;
    private int maxY;
    private int tickCount, timer, scanTimer, stateTicks, lastProgressTick, recoveries;
    private int lastPathCmd, walkRetries, chestRetries, breakTicks;
    private int exhaustedUntil;
    private boolean hasBlocked, unloaded;
    private Vec3d lastPos;
    private BlockPos walkTarget, chestTarget, breaking;

    private final List<BlockPos> toPlace = new ArrayList<>();
    private final List<BlockPos> toBreak = new ArrayList<>();
    private final Map<Item, Integer> shortage = new HashMap<>();
    private final Map<BlockPos, Integer> blacklist = new HashMap<>();
    private final Map<BlockPos, ChestInfo> chests = new HashMap<>();
    private final Set<String> warned = new HashSet<>();

    public AutoBuildPlus() {
        super(AddonTemplate.CATEGORY, "auto-build-plus",
            "Build Litematica tung tang: tu di, tu lay do trong ruong, tu sua block sai, treo may duoc.");
    }

    // =====================================================================
    // Vong doi
    // =====================================================================
    @Override
    public void onActivate() {
        SchematicPlacement placement = DataManager.getSchematicPlacementManager().getSelectedSchematicPlacement();
        if (placement == null) {
            error("Chua chon schematic placement trong Litematica.");
            toggle();
            return;
        }
        var box = placement.getEclosingBox();
        maxY = box.maxY;
        currentY = Math.min(maxY, box.minY + startLayer.get());
        tickCount = 0;
        lastProgressTick = 0;
        recoveries = 0;
        exhaustedUntil = 0;
        chests.clear();
        blacklist.clear();
        warned.clear();
        resetState();
        info("Bat dau tu tang Y=%d den Y=%d", currentY, maxY);
    }

    @Override
    public void onDeactivate() {
        stopPath();
        closeContainer();
        currentY = Integer.MIN_VALUE;
    }

    @EventHandler
    private void onJoin(GameJoinedEvent event) {
        resetState(); // vao lai server (auto reconnect) -> bo trang thai cu
    }

    @EventHandler
    private void onLeave(GameLeftEvent event) {
        resetState();
    }

    private void resetState() {
        state = State.BUILD;
        walkTarget = null;
        chestTarget = null;
        breaking = null;
        lastPos = null;
        timer = 0;
        scanTimer = 0;
        stateTicks = 0;
        toPlace.clear();
        toBreak.clear();
        shortage.clear();
        lastProgressTick = tickCount;
    }

    // =====================================================================
    // Tick chinh
    // =====================================================================
    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null || currentY == Integer.MIN_VALUE) return;
        tickCount++;

        // Mau thap -> dung lai (chong chet khi treo may)
        if (mc.player.getHealth() + mc.player.getAbsorptionAmount() < minHealth.get()) {
            stopPath();
            markProgress();
            if (tickCount % 200 == 0) warning("Mau thap, tam dung build cho hoi mau.");
            return;
        }

        // Di chuyen = co tien trien
        Vec3d p = mc.player.getPos();
        if (lastPos == null || lastPos.squaredDistanceTo(p) > 1.0) {
            lastPos = p;
            markProgress();
        }

        // Watchdog: dung yen qua lau -> khoi phuc
        if (tickCount - lastProgressTick > stuckSeconds.get() * 20) {
            recover();
            return;
        }

        switch (state) {
            case BUILD -> tickBuild();
            case TO_CHEST -> tickToChest();
            case OPEN_CHEST -> tickOpenChest();
            case TAKE -> tickTake();
        }
    }

    // =====================================================================
    // BUILD: xay tung tang
    // =====================================================================
    private void tickBuild() {
        Vec3d eye = mc.player.getEyePos();
        double r2 = range.get() * range.get();

        // Dang dap block sai: tiep tuc moi tick
        if (breaking != null) {
            if (mc.world.getBlockState(breaking).isReplaceable()) {
                breaking = null;
                onRealProgress();
            } else if (++breakTicks > 200 || !breakWrong(breaking)) {
                blacklist(breaking);
                breaking = null;
            }
            return;
        }

        if (timer-- > 0) return;
        timer = delay.get();

        WorldSchematic schematic = SchematicWorldHandler.getSchematicWorld();
        SchematicPlacement placement = DataManager.getSchematicPlacementManager().getSelectedSchematicPlacement();
        if (schematic == null || placement == null) return;

        boolean scannedNow = false;
        if (scanTimer-- <= 0) {
            scan(schematic, placement);
            scanTimer = scanInterval.get();
            scannedNow = true;
        }
        toPlace.removeIf(pos -> !mc.world.getBlockState(pos).isReplaceable());
        toBreak.removeIf(pos -> mc.world.getBlockState(pos).isReplaceable());

        // Het viec -> quet lai cho chac roi moi len tang
        if (toPlace.isEmpty() && toBreak.isEmpty()) {
            if (!scannedNow) scan(schematic, placement);
            if (toPlace.isEmpty() && toBreak.isEmpty()) {
                if (!hasBlocked && !unloaded) nextLayer();
                return;
            }
        }

        // 1) Dap block sai trong tam
        BlockPos wrong = nearestInRange(toBreak, eye, r2);
        if (wrong != null) {
            breaking = wrong;
            breakTicks = 0;
            if (!breakWrong(wrong)) {
                blacklist(wrong);
                breaking = null;
            }
            return;
        }

        // 2) Dat block
        List<BlockPos> sorted = new ArrayList<>(toPlace);
        sorted.sort(Comparator.comparingDouble(pos -> Vec3d.ofCenter(pos).squaredDistanceTo(eye)));

        int placed = 0;
        boolean anyMaterial = false;
        for (BlockPos pos : sorted) {
            Item item = schematic.getBlockState(pos).getBlock().asItem();
            if (!hasItem(item)) continue;
            anyMaterial = true;
            if (placed >= blocksPerTick.get()) continue;
            if (Vec3d.ofCenter(pos).squaredDistanceTo(eye) > r2) continue;
            if (tryPlace(pos, schematic.getBlockState(pos))) placed++;
        }

        if (placed > 0) {
            onRealProgress();
            return;
        }

        // 3) Het vat lieu -> di tim ruong
        if (!anyMaterial) {
            needMaterials();
            return;
        }

        // 4) Con vat lieu nhung chua trong tam -> di toi
        if (autoWalk.get()) walkTowards(sorted, schematic, eye, r2);
    }

    private void scan(WorldSchematic schematic, SchematicPlacement placement) {
        toPlace.clear();
        toBreak.clear();
        shortage.clear();
        hasBlocked = false;
        unloaded = false;

        var box = placement.getEclosingBox();
        Map<Item, Integer> need = new HashMap<>();

        for (int x = box.minX; x <= box.maxX; x++) {
            for (int z = box.minZ; z <= box.maxZ; z++) {
                BlockPos pos = new BlockPos(x, currentY, z);
                BlockState want = schematic.getBlockState(pos);
                if (want.isAir() || isSecondHalf(want)) continue;
                Item item = want.getBlock().asItem();
                if (item == Items.AIR) continue; // nuoc, lua... khong dat bang tay

                if (!mc.world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) {
                    unloaded = true;
                    continue;
                }

                BlockState have = mc.world.getBlockState(pos);
                if (have.getBlock() == want.getBlock()) continue; // da dung loai
                if (isBlacklisted(pos)) {
                    hasBlocked = true;
                    continue;
                }

                if (have.isReplaceable()) {
                    toPlace.add(pos);
                    need.merge(item, 1, Integer::sum);
                } else if (fixWrong.get()) {
                    toBreak.add(pos); // block sai -> can dap
                }
            }
        }

        if (!(creativePick.get() && mc.player.getAbilities().creativeMode)) {
            for (Map.Entry<Item, Integer> e : need.entrySet()) {
                int miss = e.getValue() - InvUtils.find(e.getKey()).count();
                if (miss > 0) shortage.put(e.getKey(), miss);
            }
        }
    }

    private void nextLayer() {
        if (currentY < maxY) {
            currentY++;
            info("Xong tang, len tang Y=%d", currentY);
            onRealProgress();
            scanTimer = 0;
            exhaustedUntil = 0;
            blacklist.clear();
            warned.clear();
        } else {
            info("Build xong toan bo!");
            stopPath();
            toggle();
        }
    }

    // =====================================================================
    // Dap block sai bang cup
    // =====================================================================
    private boolean breakWrong(BlockPos pos) {
        BlockState have = mc.world.getBlockState(pos);
        if (!BlockUtils.canBreak(pos, have)) return false;

        FindItemResult pick = InvUtils.findInHotbar(s -> s.isIn(ItemTags.PICKAXES));
        if (!pick.found()) {
            FindItemResult inv = InvUtils.find(s -> s.isIn(ItemTags.PICKAXES));
            if (inv.found()) {
                InvUtils.move().from(inv.slot()).toHotbarSlot(mc.player.getInventory().selectedSlot);
                return true; // dap o tick sau
            }
            warnOnce("nopick", "Khong co cup de dap block sai.");
            return false;
        }
        InvUtils.swap(pick.slot(), false);
        BlockUtils.breakBlock(pos, true);
        return true;
    }

    // =====================================================================
    // Di toi cho xay
    // =====================================================================
    private void walkTowards(List<BlockPos> sorted, WorldSchematic schematic, Vec3d eye, double r2) {
        BlockPos target = null;
        for (BlockPos pos : sorted) {
            if (!hasItem(schematic.getBlockState(pos).getBlock().asItem())) continue;
            if (Vec3d.ofCenter(pos).squaredDistanceTo(eye) <= r2) continue;
            target = pos;
            break;
        }
        if (target == null) {
            for (BlockPos pos : toBreak) {
                if (Vec3d.ofCenter(pos).squaredDistanceTo(eye) > r2) {
                    target = pos;
                    break;
                }
            }
        }
        if (target == null) {
            // Tat ca nam trong tam nhung khong dat duoc -> thuong la thieu block de tua
            warnOnce("nosupport", "Co block trong tam nhung khong dat duoc (thieu block de tua?). Thu tat require-support.");
            return;
        }

        if (!target.equals(walkTarget)) {
            walkTarget = target;
            walkRetries = 0;
        }
        if (PathManagers.get().isPathing()) return;
        if (tickCount - lastPathCmd < 40) return;

        if (++walkRetries > 4) {
            blacklist(target);
            walkTarget = null;
            return;
        }
        BlockPos stand = findStandPos(target, 3);
        issuePath(stand != null ? stand : target, stand == null);
    }

    /** Tim cho dung duoc gan target (2 block trong, co nen vung). */
    private BlockPos findStandPos(BlockPos target, int r) {
        BlockPos best = null;
        double bestD = Double.MAX_VALUE;
        Vec3d pp = mc.player.getPos();
        double reach = Math.max(1.5, range.get() - 0.5);
        Vec3d tc = Vec3d.ofCenter(target);

        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                for (int dy = -3; dy <= 1; dy++) {
                    BlockPos feet = target.add(dx, dy, dz);
                    if (feet.equals(target) || feet.up().equals(target)) continue;
                    if (!standable(feet)) continue;
                    if (Vec3d.ofCenter(feet.up()).distanceTo(tc) > reach) continue;
                    double d = feet.getSquaredDistance(pp);
                    if (d < bestD) {
                        bestD = d;
                        best = feet;
                    }
                }
            }
        }
        return best;
    }

    private boolean standable(BlockPos feet) {
        if (!mc.world.getChunkManager().isChunkLoaded(feet.getX() >> 4, feet.getZ() >> 4)) return false;
        BlockState a = mc.world.getBlockState(feet);
        BlockState b = mc.world.getBlockState(feet.up());
        BlockState c = mc.world.getBlockState(feet.down());
        return a.getCollisionShape(mc.world, feet).isEmpty() && a.getFluidState().isEmpty()
            && b.getCollisionShape(mc.world, feet.up()).isEmpty() && b.getFluidState().isEmpty()
            && !c.getCollisionShape(mc.world, feet.down()).isEmpty();
    }

    // =====================================================================
    // Lay vat lieu tu ruong
    // =====================================================================
    private void needMaterials() {
        if (tickCount < exhaustedUntil) return;
        if (!autoRestock.get()) {
            warnOnce("nomat", "Thieu vat lieu: " + missingNames());
            return;
        }
        if (shortage.isEmpty()) return;

        BlockPos chest = pickChest(shortage.keySet());
        if (chest == null) {
            warning("Het vat lieu, khong co ruong nao trong %d block chua: %s", chestRadius.get(), missingNames());
            if (stopWhenOut.get()) {
                stopPath();
                toggle();
            } else {
                exhaustedUntil = tickCount + 1200;
                chests.clear(); // 1 phut sau quet lai tu dau
            }
            return;
        }
        chestTarget = chest;
        chestRetries = 0;
        stateTicks = 0;
        state = State.TO_CHEST;
        info("Thieu vat lieu (%s), di toi ruong %s", missingNames(), chest.toShortString());
    }

    private BlockPos pickChest(Set<Item> needed) {
        BlockPos bestKnown = null, bestUnknown = null;
        double dKnown = Double.MAX_VALUE, dUnknown = Double.MAX_VALUE;
        Vec3d pp = mc.player.getPos();
        double r2 = chestRadius.get() * chestRadius.get();

        for (BlockEntity be : Utils.blockEntities()) {
            if (!(be instanceof ChestBlockEntity || be instanceof BarrelBlockEntity || be instanceof ShulkerBoxBlockEntity)) continue;
            BlockPos pos = be.getPos();
            double d = pos.getSquaredDistance(pp);
            if (d > r2) continue;

            ChestInfo info = chests.get(pos);
            boolean fresh = info != null && (tickCount - info.time()) < chestRefresh.get() * 20L;
            if (fresh) {
                if (info.items().stream().anyMatch(needed::contains) && d < dKnown) {
                    dKnown = d;
                    bestKnown = pos;
                }
            } else if (d < dUnknown) {
                dUnknown = d;
                bestUnknown = pos;
            }
        }
        return bestKnown != null ? bestKnown : bestUnknown;
    }

    private void tickToChest() {
        if (chestTarget == null || ++stateTicks > 1500) {
            if (chestTarget != null) chests.put(chestTarget, new ChestInfo(tickCount, new HashSet<>()));
            state = State.BUILD;
            return;
        }
        Vec3d c = Vec3d.ofCenter(chestTarget);
        if (mc.player.getEyePos().squaredDistanceTo(c) <= 16) { // trong tam 4 block
            stopPath();
            state = State.OPEN_CHEST;
            stateTicks = 0;
            return;
        }
        if (PathManagers.get().isPathing()) return;
        if (tickCount - lastPathCmd < 40) return;
        if (++chestRetries > 5) {
            chests.put(chestTarget, new ChestInfo(tickCount, new HashSet<>()));
            state = State.BUILD;
            return;
        }
        BlockPos stand = findStandPos(chestTarget, 2);
        issuePath(stand != null ? stand : chestTarget, false);
    }

    private void tickOpenChest() {
        stateTicks++;
        if (isContainerOpen()) {
            state = State.TAKE;
            stateTicks = 0;
            return;
        }
        if (stateTicks == 1 || stateTicks % 20 == 0) {
            BlockHitResult hit = new BlockHitResult(Vec3d.ofCenter(chestTarget), Direction.UP, chestTarget, false);
            mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
            mc.player.swingHand(Hand.MAIN_HAND);
        }
        if (stateTicks > 80) { // khong mo duoc
            chests.put(chestTarget, new ChestInfo(tickCount, new HashSet<>()));
            state = State.BUILD;
        }
    }

    private void tickTake() {
        if (!isContainerOpen()) {
            state = State.BUILD;
            return;
        }
        if (++stateTicks % 2 != 0) return;

        ScreenHandler h = mc.player.currentScreenHandler;
        int size = h.slots.size() - 36; // tru 36 o inventory nguoi choi
        int taken = 0;
        boolean full = false;

        for (int i = 0; i < size && taken < takePerClick.get(); i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (s.isEmpty()) continue;
            int need = shortage.getOrDefault(s.getItem(), 0);
            if (need <= 0) continue;
            if (mc.player.getInventory().getEmptySlot() == -1) {
                full = true;
                break;
            }
            int count = s.getCount();
            Item item = s.getItem();
            mc.interactionManager.clickSlot(h.syncId, i, 0, SlotActionType.QUICK_MOVE, mc.player);
            shortage.put(item, need - count);
            taken++;
        }

        if (taken > 0) {
            markProgress();
            return;
        }

        // Xong ruong nay: ghi nho noi dung roi dong lai
        Set<Item> left = new HashSet<>();
        for (int i = 0; i < size; i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (!s.isEmpty()) left.add(s.getItem());
        }
        chests.put(chestTarget, new ChestInfo(tickCount, full ? new HashSet<>() : left));
        mc.player.closeHandledScreen();
        state = State.BUILD;
        scanTimer = 0;
        markProgress();

        if (full) {
            warning("Inventory day, khong lay them duoc vat lieu.");
            if (stopWhenOut.get()) toggle();
        }
    }

    private boolean isContainerOpen() {
        ScreenHandler h = mc.player.currentScreenHandler;
        return h instanceof GenericContainerScreenHandler || h instanceof ShulkerBoxScreenHandler;
    }

    private void closeContainer() {
        if (mc.player != null && isContainerOpen()) mc.player.closeHandledScreen();
    }

    // =====================================================================
    // Dat block
    // =====================================================================
    private boolean hasItem(Item item) {
        if (creativePick.get() && mc.player.getAbilities().creativeMode) return true;
        return InvUtils.find(item).found();
    }

    private boolean tryPlace(BlockPos pos, BlockState want) {
        Direction side = null;
        if (requireSupport.get()) {
            for (Direction d : Direction.values()) {
                BlockState n = mc.world.getBlockState(pos.offset(d));
                if (!n.isAir() && !n.isReplaceable()) {
                    side = d;
                    break;
                }
            }
            if (side == null) return false;
        }

        Block block = want.getBlock();
        FindItemResult item = InvUtils.findInHotbar(block.asItem());
        if (!item.found()) {
            if (creativePick.get() && mc.player.getAbilities().creativeMode) {
                mc.interactionManager.clickCreativeStack(
                    block.asItem().getDefaultStack(), 36 + mc.player.getInventory().selectedSlot);
                item = InvUtils.findInHotbar(block.asItem());
            } else {
                FindItemResult inv = InvUtils.find(block.asItem());
                if (!inv.found()) return false;
                InvUtils.move().from(inv.slot()).toHotbarSlot(mc.player.getInventory().selectedSlot);
                return false; // dat o tick sau
            }
        }
        if (item.found()) InvUtils.swap(item.slot(), false);

        BlockPos neighbor = side != null ? pos.offset(side) : pos;
        Direction clickFace = side != null ? side.getOpposite() : Direction.UP;

        Vec3d hit = Vec3d.ofCenter(neighbor).add(
            clickFace.getOffsetX() * 0.5, clickFace.getOffsetY() * 0.5, clickFace.getOffsetZ() * 0.5);
        if (placeMode.get() == PlaceMode.ProtocolV2) {
            hit = new Vec3d(pos.getX() + 2 + encodeProtocol(want), hit.y, hit.z);
        }

        final Vec3d finalHit = hit;
        final BlockPos fNeighbor = neighbor;
        final Direction fFace = clickFace;
        Runnable click = () -> mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND,
            new BlockHitResult(finalHit, fFace, fNeighbor, false));

        Direction look = placeMode.get() == PlaceMode.Rotate ? lookDirectionFor(want) : null;
        if (look != null) {
            float yaw = look.getAxis().isHorizontal() ? look.asRotation() : mc.player.getYaw();
            float pitch = look == Direction.UP ? -90f : look == Direction.DOWN ? 90f : 0f;
            Rotations.rotate(yaw, pitch, click);
        } else {
            click.run();
        }
        mc.player.swingHand(Hand.MAIN_HAND);
        return true;
    }

    private Direction lookDirectionFor(BlockState state) {
        for (Property<?> p : state.getProperties()) {
            if (p.getName().equals("facing") && state.get(p) instanceof Direction f) {
                boolean sameAsLook = state.getBlock() instanceof StairsBlock || state.getBlock() instanceof FenceGateBlock;
                return sameAsLook ? f : f.getOpposite();
            }
        }
        return null;
    }

    private int encodeProtocol(BlockState state) {
        Direction facing = null;
        for (Property<?> p : state.getProperties()) {
            if (p.getName().equals("facing") && state.get(p) instanceof Direction f) facing = f;
        }
        int value = (facing != null ? facing.getId() : 6) & 0xF;

        int shift = 4;
        for (Property<?> p : state.getProperties()) {
            String n = p.getName();
            if (n.equals("facing") || n.equals("waterlogged") || n.equals("powered")) continue;
            List<?> values = new ArrayList<>(p.getValues());
            int bits = 32 - Integer.numberOfLeadingZeros(values.size() - 1);
            if (bits <= 0 || shift + bits > 20) continue;
            value |= (values.indexOf(state.get(p)) & ((1 << bits) - 1)) << shift;
            shift += bits;
        }
        return value;
    }

    /** Nua tren cua cua/cay cao, dau giuong: tu sinh ra khi dat nua duoi nen bo qua. */
    private boolean isSecondHalf(BlockState s) {
        if (s.contains(Properties.DOUBLE_BLOCK_HALF) && s.get(Properties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) return true;
        return s.contains(Properties.BED_PART) && s.get(Properties.BED_PART) == BedPart.HEAD;
    }

    // =====================================================================
    // Tien ich / chong ket
    // =====================================================================
    private BlockPos nearestInRange(List<BlockPos> list, Vec3d eye, double r2) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos p : list) {
            double d = Vec3d.ofCenter(p).squaredDistanceTo(eye);
            if (d <= r2 && d < bd) {
                bd = d;
                best = p;
            }
        }
        return best;
    }

    private void issuePath(BlockPos pos, boolean ignoreY) {
        lastPathCmd = tickCount;
        PathManagers.get().moveTo(pos, ignoreY);
    }

    private void stopPath() {
        if (PathManagers.get().isPathing()) PathManagers.get().stop();
    }

    private void blacklist(BlockPos pos) {
        blacklist.put(pos, tickCount + 600); // 30 giay
    }

    private boolean isBlacklisted(BlockPos pos) {
        Integer until = blacklist.get(pos);
        if (until == null) return false;
        if (tickCount > until) {
            blacklist.remove(pos);
            return false;
        }
        return true;
    }

    private void markProgress() {
        lastProgressTick = tickCount;
    }

    private void onRealProgress() {
        lastProgressTick = tickCount;
        recoveries = 0;
    }

    private void recover() {
        stopPath();
        closeContainer();
        if (walkTarget != null) blacklist(walkTarget);
        if (chestTarget != null && state != State.BUILD) chests.put(chestTarget, new ChestInfo(tickCount, new HashSet<>()));
        walkTarget = null;
        breaking = null;
        state = State.BUILD;
        scanTimer = 0;
        markProgress();

        if (++recoveries > maxRecoveries.get()) {
            warning("Bi ket lien tuc %d lan, tat module de an toan.", recoveries - 1);
            toggle();
        } else {
            warning("Bi ket, tu khoi phuc (%d/%d).", recoveries, maxRecoveries.get());
        }
    }

    private String missingNames() {
        return shortage.keySet().stream().map(i -> i.getName().getString()).limit(5).collect(Collectors.joining(", "));
    }

    private void warnOnce(String key, String msg) {
        if (warned.add(key)) warning(msg);
    }

    @Override
    public String getInfoString() {
        return currentY == Integer.MIN_VALUE ? null : "Y=" + currentY + " " + state.name();
    }
}
