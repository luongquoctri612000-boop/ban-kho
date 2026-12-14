package com.example.addon;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.hud.HudGroup;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class AddonTemplate extends MeteorAddon {
    public static final Logger LOG = LoggerFactory.getLogger(AddonTemplate.class);
    public static final Category CATEGORY = new Category("Ban Kho");
    public static final HudGroup HUD_GROUP = new HudGroup("Ban Kho");

    @Override
    public void onInitialize() {
        LOG.info("Ban Kho addon loaded");
        MeteorClient.EVENT_BUS.registerLambdaFactory("com.example.addon",
            (lookupInMethod, klass) -> (MethodHandles.Lookup) lookupInMethod.invoke(null, klass, MethodHandles.lookup()));
        Modules.get().add(new AutoSellKho());
    }

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(CATEGORY);
    }

    @Override
    public String getPackage() {
        return "com.example.addon";
    }

    public static class AutoSellKho extends Module {
        private enum State { IDLE, WAIT_KHO, WAIT_SELL, SELLING }

        private final SettingGroup sg = settings.getDefaultGroup();

        private final Setting<Integer> intervalSeconds = sg.add(new IntSetting.Builder()
            .name("interval-seconds")
            .description("So giay giua moi lan tu dong ban.")
            .defaultValue(60).min(5).sliderMin(5).sliderMax(600)
            .build());

        private final Setting<Integer> clickDelay = sg.add(new IntSetting.Builder()
            .name("click-delay-ticks")
            .description("So tick giua moi lan bam ban mot mon (20 tick = 1 giay).")
            .defaultValue(2).min(1).sliderMin(1).sliderMax(20)
            .build());

        private final Setting<Integer> openDelay = sg.add(new IntSetting.Builder()
            .name("open-delay-ticks")
            .description("So tick cho sau khi mo bang truoc khi bam.")
            .defaultValue(6).min(1).sliderMin(1).sliderMax(40)
            .build());

        private final Setting<String> command = sg.add(new StringSetting.Builder()
            .name("command")
            .description("Lenh mo kho (khong can dau /).")
            .defaultValue("kho")
            .build());

        private final Setting<String> sellButton = sg.add(new StringSetting.Builder()
            .name("sell-button-name")
            .description("Ten nut Ban vat pham trong kho.")
            .defaultValue("Bán vật phẩm")
            .build());

        private final Setting<List<Item>> keepItems = sg.add(new ItemListSetting.Builder()
            .name("keep-items")
            .description("Cac mon KHONG ban.")
            .defaultValue(new ArrayList<>(List.of(Items.NETHERITE_BLOCK)))
            .build());

        private State state = State.IDLE;
        private int timer, timeout, settle, delay, khoId, sellId;
        private final List<Integer> queue = new ArrayList<>();

        private Method clickMethod;
        private Object pickup, clone;

        public AutoSellKho() {
            super(CATEGORY, "auto-sell-kho", "Tu dong mo kho va ban het do (tru cac mon giu lai).");
        }

        @Override
        public void onActivate() {
            state = State.IDLE;
            timer = 40;
            queue.clear();
        }

        @EventHandler
        private void onTick(TickEvent.Post event) {
            if (mc.player == null || mc.level == null || mc.getConnection() == null || mc.gameMode == null) {
                state = State.IDLE;
                return;
            }

            AbstractContainerMenu menu = mc.player.containerMenu;
            boolean noMenu = menu == mc.player.inventoryMenu;

            switch (state) {
                case IDLE -> {
                    if (timer > 0) { timer--; return; }
                    if (!noMenu) return;
                    String cmd = command.get().trim();
                    if (cmd.startsWith("/")) cmd = cmd.substring(1);
                    mc.getConnection().sendCommand(cmd);
                    state = State.WAIT_KHO;
                    timeout = 120;
                    settle = -1;
                }
                case WAIT_KHO -> {
                    if (noMenu) {
                        if (--timeout <= 0) abort("Khong mo duoc kho.");
                        return;
                    }
                    if (settle < 0) settle = openDelay.get();
                    if (settle-- > 0) return;

                    int top = menu.slots.size() - 36;
                    String want = norm(sellButton.get());
                    int found = -1;
                    for (int i = 0; i < top; i++) {
                        ItemStack s = menu.getSlot(i).getItem();
                        if (!s.isEmpty() && norm(s.getHoverName().getString()).contains(want)) { found = i; break; }
                    }
                    if (found < 0) {
                        if (--timeout <= 0) abort("Khong thay nut Ban vat pham.");
                        return;
                    }

                    khoId = menu.containerId;
                    if (!click(menu.containerId, found, 0, false)) return;
                    state = State.WAIT_SELL;
                    timeout = 120;
                    settle = -1;
                }
                case WAIT_SELL -> {
                    if (noMenu || menu.containerId == khoId) {
                        if (--timeout <= 0) abort("Khong mo duoc bang Ban vat pham.");
                        return;
                    }
                    if (settle < 0) settle = openDelay.get();
                    if (settle-- > 0) return;

                    int top = menu.slots.size() - 36;
                    queue.clear();
                    for (int i = 0; i < top; i++) {
                        ItemStack s = menu.getSlot(i).getItem();
                        if (s.isEmpty() || keepItems.get().contains(s.getItem())) continue;
                        if (sellable(s)) queue.add(i);
                    }
                    sellId = menu.containerId;
                    delay = 0;
                    state = State.SELLING;
                }
                case SELLING -> {
                    if (noMenu || menu.containerId != sellId) { abort("Bang ban bi dong giua chung."); return; }
                    if (delay > 0) { delay--; return; }
                    if (queue.isEmpty()) {
                        mc.player.closeContainer();
                        timer = intervalSeconds.get() * 20;
                        state = State.IDLE;
                        return;
                    }
                    int slot = queue.remove(0);
                    if (!click(menu.containerId, slot, 2, true)) return;
                    delay = clickDelay.get();
                }
            }
        }

        // Bam o trong bang. Tim ham bam theo kieu tham so nen khong phu thuoc ten bi doi.
        private boolean click(int containerId, int slot, int button, boolean isClone) {
            try {
                if (clickMethod == null) {
                    for (Method m : mc.gameMode.getClass().getMethods()) {
                        Class<?>[] p = m.getParameterTypes();
                        if (p.length != 5 || p[0] != int.class || p[1] != int.class || p[2] != int.class) continue;
                        if (!p[3].isEnum() || !p[4].isAssignableFrom(mc.player.getClass())) continue;
                        Object pk = null, cl = null;
                        for (Object c : p[3].getEnumConstants()) {
                            String n = ((Enum<?>) c).name();
                            if (n.equals("PICKUP")) pk = c;
                            if (n.equals("CLONE")) cl = c;
                        }
                        if (pk != null && cl != null) {
                            clickMethod = m;
                            pickup = pk;
                            clone = cl;
                            break;
                        }
                    }
                }
                if (clickMethod == null) { abort("Khong tim thay ham bam o."); return false; }
                clickMethod.invoke(mc.gameMode, containerId, slot, button, isClone ? clone : pickup, mc.player);
                return true;
            } catch (Throwable t) {
                abort("Loi khi bam: " + t);
                return false;
            }
        }

        private void abort(String why) {
            info(why + " Thu lai sau.");
            if (mc.player != null && mc.player.containerMenu != mc.player.inventoryMenu) mc.player.closeContainer();
            queue.clear();
            timer = intervalSeconds.get() * 20;
            state = State.IDLE;
        }

        private static boolean sellable(ItemStack stack) {
            ItemLore lore = stack.get(DataComponents.LORE);
            if (lore == null) return false;
            for (Component line : lore.lines()) {
                String n = norm(line.getString());
                if (n.contains("giua") && n.contains("ban het")) return true;
            }
            return false;
        }

        private static String norm(String s) {
            String t = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .replace('đ', 'd').replace('Đ', 'd');
            return t.toLowerCase(Locale.ROOT).trim();
        }
    }
}
