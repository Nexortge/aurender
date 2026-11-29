package dev.aurender;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.client.renderer.RenderGlobal;
import dev.aurender.mixin.EntityPlayerAccessor;
import dev.aurender.mixin.EntityRendererAccessor;
import dev.aurender.mixin.RenderGlobalAccessor;

import java.io.DataInputStream;
import java.io.DataOutput;
import java.io.IOException;

/**
 * Client-only state of the local player at the end of one client tick. None of this is sent by the
 * server, so a packet-only replay cannot reproduce it. Previous-tick values are stored too, because
 * the renderer interpolates between prev and current with the partial tick.
 */
final class PlayerState {
    double x, y, z, px, py, pz;
    float yaw, pitch, pyaw, ppitch;
    float walked, pwalked;
    float camYaw, pcamYaw, camPitch, pcamPitch;
    float armYaw, parmYaw, armPitch, parmPitch;
    float swing, pswing;
    int swingInt;
    boolean swinging;
    int slot;
    boolean sprinting, sneaking, onGround;
    int useCount;
    /** RenderGlobal's cloud tick counter: it survives world changes, so it differs between sessions. */
    int cloud;

    private static final String[] CLOUD_FIELD = {"cloudTickCounter", "field_72773_u"};

    /**
     * EntityRenderer values that are smoothed or random-walked every tick and are never reset when a world
     * loads, so they depend on everything the client did before: fog brightness (2), hand FOV (2), boss
     * colour (2), torch flicker (2). Each entry is {MCP name, SRG name}.
     */
    private static final String[][] SMOOTHED = {
            {"fogColor1", "field_78539_ae"}, {"fogColor2", "field_78535_ad"},
            {"fovModifierHand", "field_78507_R"}, {"fovModifierHandPrev", "field_78506_S"},
            {"bossColorModifier", "field_82831_U"}, {"bossColorModifierPrev", "field_82832_V"},
            {"torchFlickerX", "field_78514_e"}, {"torchFlickerDX", "field_175075_L"}};
    float[] smoothed = new float[SMOOTHED.length];

    /** The pose the game itself worked out: legs, body, head and cape. Clips made before this was saved do not have it. */
    boolean hasPose;
    float limb, limbAmount, plimbAmount;
    float body, pbody, head, phead;
    double chaseX, chaseY, chaseZ, pchaseX, pchaseY, pchaseZ;
    private static final int POSE_BYTES = 7 * 4 + 6 * 8;

    /**
     * How many of the held item the client itself thought it had: it uses up blocks, pearls and snowballs at once,
     * while the server's new stack comes a ping later. -1 = empty hand, -2 = not saved (older clips).
     */
    int heldCount = -2;
    /** The held item's damage as the client had it: it wears a bow down itself when the arrow goes (-1 = empty hand). */
    int heldDamage = -1;

    /**
     * The movement input as the tick left it (live look 2): the player is drawn sneaking from it (crouch, camera dip),
     * and it is the recorded one whatever the viewer holds. Also the game's left-click wait, which decides whether
     * holding attack hits a block in the next tick (OverflowAnimations' hit while using an item).
     */
    float moveStrafe, moveForward;
    boolean jumpInput, sneakInput;
    int leftClickCounter;

    static PlayerState capture(EntityPlayerSP p) {
        PlayerState s = new PlayerState();
        s.cloud = ((RenderGlobalAccessor) Minecraft.getMinecraft().renderGlobal).aurender$getCloudTickCounter();
        EntityRendererAccessor renderer = (EntityRendererAccessor) Minecraft.getMinecraft().entityRenderer;
        s.smoothed[0] = renderer.aurender$getFogColor1();
        s.smoothed[1] = renderer.aurender$getFogColor2();
        s.smoothed[2] = renderer.aurender$getFovModifierHand();
        s.smoothed[3] = renderer.aurender$getFovModifierHandPrev();
        s.smoothed[4] = renderer.aurender$getBossColorModifier();
        s.smoothed[5] = renderer.aurender$getBossColorModifierPrev();
        s.smoothed[6] = renderer.aurender$getTorchFlickerX();
        s.smoothed[7] = renderer.aurender$getTorchFlickerDX();
        s.x = p.posX; s.y = p.posY; s.z = p.posZ;
        s.px = p.prevPosX; s.py = p.prevPosY; s.pz = p.prevPosZ;
        s.yaw = p.rotationYaw; s.pitch = p.rotationPitch;
        s.pyaw = p.prevRotationYaw; s.ppitch = p.prevRotationPitch;
        s.walked = p.distanceWalkedModified; s.pwalked = p.prevDistanceWalkedModified;
        s.camYaw = p.cameraYaw; s.pcamYaw = p.prevCameraYaw;
        s.camPitch = p.cameraPitch; s.pcamPitch = p.prevCameraPitch;
        s.armYaw = p.renderArmYaw; s.parmYaw = p.prevRenderArmYaw;
        s.armPitch = p.renderArmPitch; s.parmPitch = p.prevRenderArmPitch;
        s.swing = p.swingProgress; s.pswing = p.prevSwingProgress;
        s.swingInt = p.swingProgressInt;
        s.swinging = p.isSwingInProgress;
        s.slot = p.inventory.currentItem;
        s.sprinting = p.isSprinting();
        s.sneaking = p.isSneaking();
        s.onGround = p.onGround;
        s.useCount = p.isUsingItem() ? p.getItemInUseCount() : 0;
        s.hasPose = true;
        s.limb = p.limbSwing; s.limbAmount = p.limbSwingAmount; s.plimbAmount = p.prevLimbSwingAmount;
        s.body = p.renderYawOffset; s.pbody = p.prevRenderYawOffset;
        s.head = p.rotationYawHead; s.phead = p.prevRotationYawHead;
        s.chaseX = p.chasingPosX; s.chaseY = p.chasingPosY; s.chaseZ = p.chasingPosZ;
        s.pchaseX = p.prevChasingPosX; s.pchaseY = p.prevChasingPosY; s.pchaseZ = p.prevChasingPosZ;
        net.minecraft.item.ItemStack held = p.inventory.getCurrentItem();
        s.heldCount = held == null ? -1 : held.stackSize;
        s.heldDamage = held == null ? -1 : held.getItemDamage();
        if (p.movementInput != null) {
            s.moveStrafe = p.movementInput.moveStrafe;
            s.moveForward = p.movementInput.moveForward;
            s.jumpInput = p.movementInput.jump;
            s.sneakInput = p.movementInput.sneak;
        }
        s.leftClickCounter = ((dev.aurender.mixin.MinecraftAccessor) Minecraft.getMinecraft()).aurender$getLeftClickCounter();
        return s;
    }

    void applyTo(EntityPlayerSP p) {
        ((RenderGlobalAccessor) Minecraft.getMinecraft().renderGlobal).aurender$setCloudTickCounter(cloud);
        EntityRendererAccessor renderer = (EntityRendererAccessor) Minecraft.getMinecraft().entityRenderer;
        renderer.aurender$setFogColor1(smoothed[0]);
        renderer.aurender$setFogColor2(smoothed[1]);
        renderer.aurender$setFovModifierHand(smoothed[2]);
        renderer.aurender$setFovModifierHandPrev(smoothed[3]);
        renderer.aurender$setBossColorModifier(smoothed[4]);
        renderer.aurender$setBossColorModifierPrev(smoothed[5]);
        renderer.aurender$setTorchFlickerX(smoothed[6]);
        renderer.aurender$setTorchFlickerDX(smoothed[7]);
        p.setPosition(x, y, z);
        p.prevPosX = px; p.prevPosY = py; p.prevPosZ = pz;
        p.lastTickPosX = px; p.lastTickPosY = py; p.lastTickPosZ = pz;
        p.rotationYaw = yaw; p.rotationPitch = pitch;
        p.prevRotationYaw = pyaw; p.prevRotationPitch = ppitch;
        p.motionX = 0; p.motionY = 0; p.motionZ = 0;
        p.distanceWalkedModified = walked; p.prevDistanceWalkedModified = pwalked;
        p.cameraYaw = camYaw; p.prevCameraYaw = pcamYaw;
        p.cameraPitch = camPitch; p.prevCameraPitch = pcamPitch;
        p.renderArmYaw = armYaw; p.prevRenderArmYaw = parmYaw;
        p.renderArmPitch = armPitch; p.prevRenderArmPitch = parmPitch;
        p.swingProgress = swing; p.prevSwingProgress = pswing;
        p.swingProgressInt = swingInt;
        p.isSwingInProgress = swinging;
        p.inventory.currentItem = slot;
        p.setSprinting(sprinting);
        p.setSneaking(sneaking);
        p.onGround = onGround;
        // written directly: setItemInUse does nothing when the stack is the one already in use, so the count (the bow's
        // pull, how far the eating is) would stay where the first tick of the use left it
        net.minecraft.item.ItemStack held = useCount > 0 ? p.getHeldItem() : null;
        if (held != null) {
            ((EntityPlayerAccessor) p).aurender$setItemInUse(held);
            ((EntityPlayerAccessor) p).aurender$setItemInUseCount(useCount);
        } else {
            p.clearItemInUse();
        }
        if (hasPose) {
            p.limbSwing = limb; p.limbSwingAmount = limbAmount; p.prevLimbSwingAmount = plimbAmount;
            p.renderYawOffset = body; p.prevRenderYawOffset = pbody;
            p.rotationYawHead = head; p.prevRotationYawHead = phead;
            p.chasingPosX = chaseX; p.chasingPosY = chaseY; p.chasingPosZ = chaseZ;
            p.prevChasingPosX = pchaseX; p.prevChasingPosY = pchaseY; p.prevChasingPosZ = pchaseZ;
        }
        applyHeldCount(p);
        if (!LiveLook.oldBehaviour) {
            if (p.movementInput != null) {
                p.movementInput.moveStrafe = moveStrafe;
                p.movementInput.moveForward = moveForward;
                p.movementInput.jump = jumpInput;
                p.movementInput.sneak = sneakInput;
            }
            ((dev.aurender.mixin.MinecraftAccessor) Minecraft.getMinecraft()).aurender$setLeftClickCounter(leftClickCounter);
        }
    }

    /**
     * Before the tick that ends in this state: the slot and held count, as the live tick had them when it updated the
     * hand (ItemRenderer), so a hotbar switch shows on the same tick as live and not one later.
     */
    void applyHotbar(EntityPlayerSP p) {
        p.inventory.currentItem = slot;
        applyHeldCount(p);
    }

    /**
     * Uses up the held item the way the live client did: on the same stack, not a new one. When the server's stack
     * with the new count arrives later it then matches what is held, as it did live, so the hand does not dip as
     * if another item had been picked (and the count on the hotbar changes when it did live). Never makes items.
     */
    private void applyHeldCount(EntityPlayerSP p) {
        if (heldCount < -1) {
            return;
        }
        net.minecraft.item.ItemStack held = p.inventory.getCurrentItem();
        if (held == null) {
            return;
        }
        if (heldCount == -1) {
            // the last one was used up: the live client emptied the slot at once
            p.inventory.mainInventory[p.inventory.currentItem] = null;
            return;
        } else if (heldCount < held.stackSize) {
            held.stackSize = heldCount;
        }
        // the live client wore the item down itself (a bow on release, a sword on a hit): on the same stack, so the
        // server's worn stack a ping later matches what is held and the hand does not dip as if another item was picked
        if (heldDamage > held.getItemDamage() && held.isItemStackDamageable() && !LiveLook.oldBehaviour) {
            held.setItemDamage(heldDamage);
        }
    }

    void write(DataOutput o) throws IOException {
        o.writeDouble(x); o.writeDouble(y); o.writeDouble(z);
        o.writeDouble(px); o.writeDouble(py); o.writeDouble(pz);
        o.writeFloat(yaw); o.writeFloat(pitch); o.writeFloat(pyaw); o.writeFloat(ppitch);
        o.writeFloat(walked); o.writeFloat(pwalked);
        o.writeFloat(camYaw); o.writeFloat(pcamYaw); o.writeFloat(camPitch); o.writeFloat(pcamPitch);
        o.writeFloat(armYaw); o.writeFloat(parmYaw); o.writeFloat(armPitch); o.writeFloat(parmPitch);
        o.writeFloat(swing); o.writeFloat(pswing);
        o.writeInt(swingInt);
        o.writeBoolean(swinging);
        o.writeInt(slot);
        o.writeBoolean(sprinting); o.writeBoolean(sneaking); o.writeBoolean(onGround);
        o.writeInt(useCount);
        o.writeInt(cloud);
        for (float f : smoothed) {
            o.writeFloat(f);
        }
        o.writeFloat(limb); o.writeFloat(limbAmount); o.writeFloat(plimbAmount);
        o.writeFloat(body); o.writeFloat(pbody); o.writeFloat(head); o.writeFloat(phead);
        o.writeDouble(chaseX); o.writeDouble(chaseY); o.writeDouble(chaseZ);
        o.writeDouble(pchaseX); o.writeDouble(pchaseY); o.writeDouble(pchaseZ);
        o.writeInt(heldCount);
        o.writeFloat(moveStrafe); o.writeFloat(moveForward);
        o.writeBoolean(jumpInput); o.writeBoolean(sneakInput);
        o.writeInt(leftClickCounter);
        o.writeInt(heldDamage);
    }

    static PlayerState read(DataInputStream i) throws IOException {
        PlayerState s = new PlayerState();
        s.x = i.readDouble(); s.y = i.readDouble(); s.z = i.readDouble();
        s.px = i.readDouble(); s.py = i.readDouble(); s.pz = i.readDouble();
        s.yaw = i.readFloat(); s.pitch = i.readFloat(); s.pyaw = i.readFloat(); s.ppitch = i.readFloat();
        s.walked = i.readFloat(); s.pwalked = i.readFloat();
        s.camYaw = i.readFloat(); s.pcamYaw = i.readFloat(); s.camPitch = i.readFloat(); s.pcamPitch = i.readFloat();
        s.armYaw = i.readFloat(); s.parmYaw = i.readFloat(); s.armPitch = i.readFloat(); s.parmPitch = i.readFloat();
        s.swing = i.readFloat(); s.pswing = i.readFloat();
        s.swingInt = i.readInt();
        s.swinging = i.readBoolean();
        s.slot = i.readInt();
        s.sprinting = i.readBoolean(); s.sneaking = i.readBoolean(); s.onGround = i.readBoolean();
        s.useCount = i.readInt();
        s.cloud = i.readInt();
        for (int k = 0; k < s.smoothed.length; k++) {
            s.smoothed[k] = i.readFloat();
        }
        if (i.available() >= POSE_BYTES) {
            s.hasPose = true;
            s.limb = i.readFloat(); s.limbAmount = i.readFloat(); s.plimbAmount = i.readFloat();
            s.body = i.readFloat(); s.pbody = i.readFloat(); s.head = i.readFloat(); s.phead = i.readFloat();
            s.chaseX = i.readDouble(); s.chaseY = i.readDouble(); s.chaseZ = i.readDouble();
            s.pchaseX = i.readDouble(); s.pchaseY = i.readDouble(); s.pchaseZ = i.readDouble();
        }
        if (i.available() >= 4) {
            s.heldCount = i.readInt();
        }
        s.moveStrafe = i.readFloat(); s.moveForward = i.readFloat();
        s.jumpInput = i.readBoolean(); s.sneakInput = i.readBoolean();
        s.leftClickCounter = i.readInt();
        s.heldDamage = i.readInt();
        return s;
    }
}
