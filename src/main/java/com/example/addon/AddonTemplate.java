package com.example.addon;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class AddonTemplate extends MeteorAddon {
    public static final Logger LOG = LoggerFactory.getLogger(AddonTemplate.class);
    public static final Category CATEGORY = new Category("Ban Kho");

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
        private int timer, timeout, settle, delay;
        private final List<Integer> queue = new ArrayList<>();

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
            if (mc.player == null || mc.world == null || mc.getNetworkHandler() == null) {
                state = State.IDLE;
                return;
            }

            switch (state) {
                case IDLE -> {
                    if (timer > 0) { timer--; return; }
                    if (mc.currentScreen != null) return;
                    String cmd = command.get().trim();
                    if (cmd.startsWith("/")) cmd = cmd.substring(1);
                    mc.getNetworkHandler().sendChatCommand(cmd);
                    state = State.WAIT_KHO;
                    timeout = 100;
                    settle = -1;
                }
                case WAIT_KHO -> {
                    if (!screenTitleIs("kho")) {
                        if (--timeout <= 0) abort("Khong mo duoc kho.");
                        return;
                    }
                    if (settle < 0) settle = openDelay.get();
                    if (settle-- > 0) return;

                    ScreenHandler h = ((HandledScreen<?>) mc.currentScreen).getScreenHandler();
                    int top = h.slots.size() - 36;
                    String want = norm(sellButton.get());
                    int found = -1;
                    for (int i = 0; i < top; i++) {
                        ItemStack s = h.getSlot(i).getStack();
                        if (!s.isEmpty() && norm(s.getName().getString()).contains(want)) { found = i; break; }
                    }
                    if (found < 0) { abort("Khong thay nut Ban vat pham."); return; }

                    mc.interactionManager.clickSlot(h.syncId, found, 0, SlotActionType.PICKUP, mc.player);
                    state = State.WAIT_SELL;
                    timeout = 100;
                    settle = -1;
                }
                case WAIT_SELL -> {
                    if (!screenTitleIs("ban vat pham")) {
                        if (--timeout <= 0) abort("Khong mo duoc bang Ban vat pham.");
                        return;
                    }
                    if (settle < 0) settle = openDelay.get();
                    if (settle-- > 0) return;

                    ScreenHandler h = ((HandledScreen<?>) mc.currentScreen).getScreenHandler();
                    int top = h.slots.size() - 36;
                    queue.clear();
                    for (int i = 0; i < top; i++) {
                        ItemStack s = h.getSlot(i).getStack();
                        if (s.isEmpty() || keepItems.get().contains(s.getItem())) continue;
                        if (sellable(s)) queue.add(i);
                    }
                    delay = 0;
                    state = State.SELLING;
                }
                case SELLING -> {
                    if (!screenTitleIs("ban vat pham")) { abort("Bang ban bi dong giua chung."); return; }
                    if (delay > 0) { delay--; return; }
                    if (queue.isEmpty()) {
                        mc.player.closeHandledScreen();
                        timer = intervalSeconds.get() * 20;
                        state = State.IDLE;
                        return;
                    }
                    ScreenHandler h = ((HandledScreen<?>) mc.currentScreen).getScreenHandler();
                    int slot = queue.remove(0);
                    mc.interactionManager.clickSlot(h.syncId, slot, 2, SlotActionType.CLONE, mc.player);
                    delay = clickDelay.get();
                }
            }
        }

        private void abort(String why) {
            info(why + " Thu lai sau.");
            if (mc.currentScreen instanceof HandledScreen<?> && mc.player != null) mc.player.closeHandledScreen();
            queue.clear();
            timer = intervalSeconds.get() * 20;
            state = State.IDLE;
        }

        private boolean screenTitleIs(String wanted) {
            if (!(mc.currentScreen instanceof HandledScreen<?> s)) return false;
            return norm(s.getTitle().getString()).equals(wanted);
        }

        private static boolean sellable(ItemStack stack) {
            LoreComponent lore = stack.get(DataComponentTypes.LORE);
            if (lore == null) return false;
            for (Text line : lore.lines()) {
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
