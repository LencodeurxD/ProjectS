package npcllama;

import java.util.EnumSet;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

public class NpcEntity extends PathfinderMob {
    private static final EntityDataAccessor<String> APPARENCE =
            SynchedEntityData.defineId(NpcEntity.class, EntityDataSerializers.STRING);
    private String perso = "margo";
    private UUID suit;

    public NpcEntity(EntityType<? extends NpcEntity> type, Level level) {
        super(type, level);
        setPersistenceRequired();
    }

    public static AttributeSupplier.Builder attributs() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.FOLLOW_RANGE, 48);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(APPARENCE, "steve");
    }

    @Override
    protected void registerGoals() {
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(1, new SuivreGoal());
        goalSelector.addGoal(2, new LookAtPlayerGoal(this, Player.class, 8.0F));
        goalSelector.addGoal(3, new RandomLookAroundGoal(this));
    }

    public void configurer(String id, Reglages.Perso p) {
        perso = id;
        entityData.set(APPARENCE, p.apparence == null ? "steve" : p.apparence);
        setCustomName(Component.literal(p.nom));
        setCustomNameVisible(true);
        setInvulnerable(true);
    }

    public String getPerso() {
        return perso;
    }

    public String getApparence() {
        return entityData.get(APPARENCE);
    }

    public void suivre(UUID joueur) {
        suit = joueur;
        if (joueur == null) {
            getNavigation().stop();
        }
    }

    @Override
    public boolean removeWhenFarAway(double distance) {
        return false;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putString("Perso", perso);
        tag.putString("Apparence", getApparence());
        if (suit != null) {
            tag.putUUID("Suit", suit);
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.contains("Perso")) {
            perso = tag.getString("Perso");
            entityData.set(APPARENCE, tag.getString("Apparence"));
        }
        suit = tag.hasUUID("Suit") ? tag.getUUID("Suit") : null;
    }

    private class SuivreGoal extends Goal {
        private Player cible;
        private int recalcul;

        SuivreGoal() {
            setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            cible = suit == null ? null : level().getPlayerByUUID(suit);
            return cible != null && distanceToSqr(cible) > 9;
        }

        @Override
        public void start() {
            recalcul = 0;
        }

        @Override
        public void tick() {
            getLookControl().setLookAt(cible, 30.0F, 30.0F);
            if (--recalcul <= 0) {
                recalcul = 10;
                getNavigation().moveTo(cible, 1.0);
            }
        }

        @Override
        public void stop() {
            getNavigation().stop();
        }
    }
}
