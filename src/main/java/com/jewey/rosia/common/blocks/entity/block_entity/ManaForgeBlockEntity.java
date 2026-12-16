package com.jewey.rosia.common.blocks.entity.block_entity;

import static com.jewey.rosia.Rosia.MOD_ID;
import static net.dries007.tfc.common.capabilities.heat.HeatCapability.adjustTempTowards;
import static net.dries007.tfc.common.capabilities.heat.HeatCapability.targetDeviceTemp;

import com.jewey.rosia.common.blocks.block.fire_box;
import com.jewey.rosia.common.blocks.block.mana_forge;
import com.jewey.rosia.common.blocks.entity.ModBlockEntities;
import com.jewey.rosia.common.container.ManaForgeContainer;
import com.jewey.rosia.networking.ModMessages;
import com.jewey.rosia.networking.packet.EnergySyncS2CPacket;
import java.util.Arrays;
import javax.annotation.Nullable;
import net.dries007.tfc.common.blockentities.TickableInventoryBlockEntity;
import net.dries007.tfc.common.capabilities.Capabilities;
import net.dries007.tfc.common.capabilities.PartialItemHandler;
import net.dries007.tfc.common.capabilities.food.FoodCapability;
import net.dries007.tfc.common.capabilities.food.FoodTraits;
import net.dries007.tfc.common.capabilities.heat.HeatCapability;
import net.dries007.tfc.common.recipes.HeatingRecipe;
import net.dries007.tfc.common.recipes.inventory.ItemStackInventory;
import net.dries007.tfc.util.Helpers;
import net.dries007.tfc.util.IntArrayBuilder;
import net.dries007.tfc.util.calendar.ICalendarTickable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.ItemStackHandler;
import org.jetbrains.annotations.NotNull;
import vazkii.botania.api.BotaniaForgeCapabilities;
import vazkii.botania.api.mana.ManaReceiver;

public class ManaForgeBlockEntity extends TickableInventoryBlockEntity<ItemStackHandler> implements ICalendarTickable, MenuProvider, ManaReceiver
{
    public static final int SLOT_INPUT_MIN = 0;
    public static final int SLOT_INPUT_MAX = 4;
    public static final int SLOT_EXTRA_MIN = 5;
    public static final int SLOT_EXTRA_MAX = 5;

    public int MANA;

    protected final ContainerData syncableData;
    private final HeatingRecipe[] cachedRecipes = new HeatingRecipe[5];
    private boolean needsSlotUpdate = false;
    private float temperature; // Current Temperature
    private float burnTemperature; // Temperature provided from the current item of fuel
    private long lastPlayerTick; // Last player tick this forge was ticked (for purposes of catching up)
    private boolean needsRecipeUpdate; // Set to indicate on tick, the cached recipes need to be re-updated
    private LazyOptional<ManaReceiver> manaReceiverCap = LazyOptional.of(() -> this);

    private final ItemStackHandler itemHandler = new ItemStackHandler(6)
    {
        @Override
        protected void onContentsChanged(int slot)
        {
            setChanged();
        }
    };
    public @NotNull Component getDisplayName()
    {
        return NAME;
    }

    private static final Component NAME = Component.translatable(MOD_ID + ".block_entity.mana_forge");

    public ManaForgeBlockEntity(BlockPos pos, BlockState state)
    {
        super(ModBlockEntities.MANA_FORGE_BLOCK_ENTITY.get(), pos, state, defaultInventory(6), NAME);
        MANA = 0;

        temperature = 0;
        burnTemperature = 0;
        lastPlayerTick = Integer.MIN_VALUE;
        syncableData = new IntArrayBuilder().add(() -> (int) temperature, value -> temperature = value)
                .add(() -> (int) burnTemperature, value -> burnTemperature = value)
                .add(() -> this.MANA, value -> this.MANA = value);

        Arrays.fill(cachedRecipes, null);

        sidedInventory.on(new PartialItemHandler(inventory).insert(0, 1, 2, 3, 4), Direction.UP)
                .on(new PartialItemHandler(inventory).extract(0, 1, 2, 3, 4), Direction.DOWN)
                .on(new PartialItemHandler(inventory).insert(SLOT_EXTRA_MAX).extract(SLOT_EXTRA_MAX), Direction.Plane.HORIZONTAL);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, ManaForgeBlockEntity forge)
    {
        forge.checkForLastTickSync();
        forge.checkForCalendarUpdate();

        if (forge.needsRecipeUpdate)
        {
            forge.needsRecipeUpdate = false;
        }

        boolean isRaining = level.isRainingAt(pos);

        if (state.getValue(mana_forge.HEAT) > 0)
        {
            if (isRaining && level.random.nextFloat() < 0.15F)
            {
                Helpers.playSound(level, pos, SoundEvents.LAVA_EXTINGUISH);
            }
        }

        // Always update temperature until the forge is not hot anymore
        if (forge.temperature > 0 || forge.burnTemperature > 0)
        {
            forge.temperature = adjustDeviceTemp(forge.temperature, forge.burnTemperature, 0, isRaining);

            HeatCapability.provideHeatTo(level, pos.above(), forge.temperature);

            for (int i = SLOT_INPUT_MIN; i <= SLOT_INPUT_MAX; i++)
            {
                ItemStack stack = forge.inventory.getStackInSlot(i);
                int slot = i;
                stack.getCapability(HeatCapability.CAPABILITY).ifPresent(cap -> {
                    // Update temperature of item
                    float itemTemp = cap.getTemperature();
                    if (forge.temperature > itemTemp)
                    {
                        HeatCapability.addTemp(cap, forge.temperature, 6); // Heat items quicker (3 -> 6) 2x speed
                    }

                    // Handle possible melting, or conversion (if reach 1599 = pit kiln temperature)
                    forge.handleInputMelting(stack, slot);
                });
            }

            forge.markForSync();
        }

        // Update heat level
        if (state.getValue(mana_forge.HEAT) > 0 && forge.temperature > 0)
        {
            int heatLevel = Mth.clamp((int) (forge.temperature / 1550 * 6) + 1, 1, 7); // scaled 1 through 7
            if (heatLevel != state.getValue(mana_forge.HEAT))
            {
                level.setBlockAndUpdate(pos, state.setValue(mana_forge.HEAT, heatLevel));
                forge.markForSync();
            }
        }
        if (state.getValue(fire_box.HEAT) == 0 && forge.burnTemperature != 0)
        {
            level.setBlock(pos, state.setValue(mana_forge.HEAT, 1), Block.UPDATE_ALL);
        }
        if (state.getValue(mana_forge.HEAT) > 0 && forge.temperature == 0)
        {
            level.setBlockAndUpdate(pos, state.setValue(mana_forge.HEAT, 0));
        }

        // Consume energy
        if (forge.temperature > 0 && forge.burnTemperature > 0 && forge.burnTemperature >= forge.temperature)
        {
            int energyUse = Mth.clamp((int) ((forge.temperature / 1550) * 4), 1, 4);
            forge.MANA = forge.MANA - energyUse;

            forge.onManaChanged();
            forge.markForSync();
        }

        // Turn off when no energy remaining
        if (forge.MANA <= 0)
        {
            forge.burnTemperature = 0;
            forge.markForSync();
        }
    }

    public InteractionResult upTemp(ServerPlayer player, int i)
    {
        if (MANA > 0)
        {
            burnTemperature = Mth.clamp(burnTemperature + i, 0, 1550);
            return InteractionResult.SUCCESS;
        }
        return InteractionResult.PASS;
    }
    public InteractionResult downTemp(ServerPlayer player, int i)
    {
        if (MANA > 0)
        {
            burnTemperature = Mth.clamp(burnTemperature - i, 0, 1550);
            return InteractionResult.SUCCESS;
        }
        return InteractionResult.PASS;
    }
    public InteractionResult setTemp0(ServerPlayer player, int i)
    {
        burnTemperature = i;
        return InteractionResult.SUCCESS;
    }

    public static float adjustDeviceTemp(float temp, float baseTarget, int airTicks, boolean isRaining)
    {
        float target = targetDeviceTemp(baseTarget, airTicks, isRaining);
        if (temp != target)
        {
            float deltaPositive = 2.0F; // Raise temperature 2x faster (ON)
            float deltaNegative = 6.0F; // Lower temperature 6x faster (OFF)

            return adjustTempTowards(temp, target, deltaPositive, deltaNegative);
        } else
        {
            return target;
        }
    }

    public void setManaLevel(int mana)
    {
        this.MANA = mana;
    }

    private void onManaChanged()
    {
        setChanged();
        if (level != null && !level.isClientSide)
        {
            ModMessages.sendToClients(new EnergySyncS2CPacket(this.MANA, getBlockPos()));
        }
    }

    public int getMaxMana() {
        return 1000;
    }

    @Override
    public Level getManaReceiverLevel()
    {
        return this.getLevel();
    }

    @Override
    public BlockPos getManaReceiverPos()
    {
        return this.getBlockPos();
    }

    @Override
    public int getCurrentMana()
    {
        return this.MANA;
    }

    @Override
    public boolean isFull()
    {
        return getCurrentMana() >= getMaxMana();
    }

    @Override
    public void receiveMana(int mana)
    {
        this.MANA = Math.min(this.MANA + mana, this.getMaxMana());
        onManaChanged();
    }

    @Override
    public boolean canReceiveManaFromBursts()
    {
        return !this.isFull();
    }

    @Override
    public void onCalendarUpdate(long l)
    {
    }

    @Override
    public long getLastCalendarUpdateTick()
    {
        return lastPlayerTick;
    }

    @Override
    public void setLastCalendarUpdateTick(long l)
    {
        lastPlayerTick = l;
    }

    public ContainerData getSyncableData()
    {
        return syncableData;
    }

    public float getTemperature()
    {
        return temperature;
    }
    public float getBurnTemperature()
    {
        return burnTemperature;
    }

    @Nullable
    @Override
    public AbstractContainerMenu createMenu(int windowID, Inventory playerInv, Player player)
    {
        ModMessages.sendToClients(new EnergySyncS2CPacket(this.getCurrentMana(), getBlockPos()));
        return ManaForgeContainer.create(this, playerInv, windowID);
    }

    @Override
    public <T> @NotNull LazyOptional<T> getCapability(@NotNull Capability<T> cap, @Nullable Direction side) {
        if (cap == BotaniaForgeCapabilities.MANA_RECEIVER) {
            return manaReceiverCap.cast();
        }
        return super.getCapability(cap, side);
    }

    @Override
    public void onLoadAdditional()
    {
        manaReceiverCap = LazyOptional.of(() -> this);
        if (level != null && !level.isClientSide)
        {
            updateCachedRecipes();
        }
    }

    // 3. Invalidate it when the BlockEntity unloads
    @Override
    public void invalidateCaps()
    {
        super.invalidateCaps();
        manaReceiverCap.invalidate();
    }

    @Override
    public void loadAdditional(CompoundTag nbt)
    {
        temperature = nbt.getFloat("temperature");
        burnTemperature = nbt.getFloat("burnTemperature");
        lastPlayerTick = nbt.getLong("lastPlayerTick");
        MANA = nbt.getInt("energy");
        super.loadAdditional(nbt);
    }

    @Override
    public void saveAdditional(CompoundTag nbt)
    {
        nbt.putFloat("temperature", temperature);
        nbt.putFloat("burnTemperature", burnTemperature);
        nbt.putLong("lastPlayerTick", lastPlayerTick);
        nbt.putInt("energy", this.getCurrentMana());
        super.saveAdditional(nbt);
    }

    public void drops()
    {
        SimpleContainer inventory = new SimpleContainer(itemHandler.getSlots());
        for (int i = 0; i < itemHandler.getSlots(); i++)
        {
            inventory.setItem(i, itemHandler.getStackInSlot(i));
        }

        Containers.dropContents(this.level, this.worldPosition, inventory);
    }

    @Override
    public void setAndUpdateSlots(int slot)
    {
        super.setAndUpdateSlots(slot);
        needsSlotUpdate = true;
        updateCachedRecipes();
    }

    @Override
    public int getSlotStackLimit(int slot)
    {
        return 1;
    }

    @Override
    public boolean isItemValid(int slot, ItemStack stack)
    {
        if (slot <= SLOT_INPUT_MAX)
        {
            return Helpers.mightHaveCapability(stack, HeatCapability.CAPABILITY) && !Helpers.mightHaveCapability(stack, FoodCapability.CAPABILITY);
        } else
        {
            return Helpers.mightHaveCapability(stack, Capabilities.FLUID_ITEM, HeatCapability.CAPABILITY);
        }
    }

    private void handleInputMelting(ItemStack stack, int startIndex)
    {
        HeatingRecipe recipe = cachedRecipes[startIndex - SLOT_INPUT_MIN];
        stack.getCapability(HeatCapability.CAPABILITY).ifPresent(cap -> {
            if (recipe != null && recipe.isValidTemperature(cap.getTemperature()))
            {
                // Handle possible metal output
                final ItemStackInventory inventory = new ItemStackInventory(stack);
                FluidStack fluidStack = recipe.assembleFluid(inventory);
                ItemStack outputStack = recipe.assemble(inventory, level.registryAccess());
                float itemTemperature = cap.getTemperature();

                // Loop through all input slots
                for (int slot = SLOT_EXTRA_MIN; slot <= SLOT_EXTRA_MAX; slot++)
                {
                    fluidStack = Helpers.mergeOutputFluidIntoSlot(this.inventory, fluidStack, itemTemperature, slot);
                    if (fluidStack.isEmpty())
                        break;
                }

                FoodCapability.applyTrait(outputStack, FoodTraits.CHARCOAL_GRILLED); // Food shouldn't be allowed but... just in case
                this.inventory.setStackInSlot(startIndex, outputStack);
            }
        });
    }

    private void updateCachedRecipes()
    {
        // cache heat recipes for each input
        assert level != null;
        for (int i = SLOT_INPUT_MIN; i <= SLOT_INPUT_MAX; i++)
        {
            cachedRecipes[i - SLOT_INPUT_MIN] = null;
            ItemStack inputStack = inventory.getStackInSlot(i);
            if (!inputStack.isEmpty())
            {
                cachedRecipes[i - SLOT_INPUT_MIN] = HeatingRecipe.getRecipe(new ItemStackInventory(inputStack));
            }
        }
    }

    @Override
    public void clearContent()
    {

    }
}
