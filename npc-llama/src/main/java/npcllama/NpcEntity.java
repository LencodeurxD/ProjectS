package npcllama;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.control.BodyRotationControl;
import net.minecraft.world.entity.ai.control.LookControl;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.OpenDoorGoal;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.ai.util.LandRandomPos;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Blaze;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Pillager;
import net.minecraft.world.entity.monster.Witch;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.phys.Vec3;

/**
 * PNJ piloté par buts réels et synchronisé au tick avec Cerveau.java (1.21.1 Fabric / Mojang mappings) :
 * - Gel ABSOLU pendant l'écriture (Cerveau appelle definirEcriture(true/false) exactement quand
 *   l'indicateur "est en train d'écrire..." apparaît et disparaît) : 0 pas, 0 sneak, 0 saut, 0 rotation.
 * - Zéro sneak ou saut gratuit : le sneak ne répond qu'au joueur qui s'accroupit devant elle.
 * - Ne fixe jamais une fleur/bûche de loin en marchant : regarde devant sur son chemin et ne vise
 *   le bloc qu'à moins de 4 blocs.
 * - Vraie mémoire de repères (lac, arbre, fleur, coffre/établi) + GuiderJoueurGoal quand on lui demande
 *   de montrer un lieu réellement vu (zéro invention ni rond dans l'eau).
 * - 3 modes interconnectés : OBJECTIF, SOCIAL, ENNUI.
 */
public class NpcEntity extends PathfinderMob {
    public enum Geste { SALUER, RIRE, FRAPPER }

    private enum Mode { OBJECTIF, SOCIAL, ENNUI }
    private enum Objectif {
        AUCUN, COUPER_BOIS, CRAFT_PLANCHES, EXPLORER, CUEILLIR_FLEURS, OFFRIR_CADEAU, OBSERVER_JOUEUR, INVENTAIRE_PAUSE
    }
    private enum EnnuiTache {
        RIEN, CASSER_FEUILLES, RAMASSER_HERBE, MARCHER_CALME
    }
    private enum PlanHumain {
        AUCUN, BOIS_ET_PLANCHES, EXPLORER_HORIZON, CUEILLIR_FLEUR, OFFRIR_AU_JOUEUR
    }

    private static final EntityDataAccessor<String> APPARENCE =
            SynchedEntityData.defineId(NpcEntity.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Boolean> EN_ECRITURE =
            SynchedEntityData.defineId(NpcEntity.class, EntityDataSerializers.BOOLEAN);
    private String perso = "margo";
    private UUID suit;
    private boolean reste;
    private Geste geste;
    private int gesteTicks;
    private static final int TERRE_VOULUE = 8;
    private final SimpleContainer sac = new SimpleContainer(27);
    private Mob proie;
    private int terreAMiner;
    private int hauteurDepart;
    private UUID demandeur;
    private String resultat;
    private long heureResultat;
    private String compteRendu;
    private int essaisCompteRendu;
    private final SimpleContainer cadeaux = new SimpleContainer(9);
    private int faveurs;
    private long finOrdre;
    private boolean chasse;
    private long prochaineChasse;
    private long prochainGibier;
    private long prochainRepas;
    private long prochaineFleur;
    private long prochaineVantardise;

    // 3 modes + mémoire spatiale + plan mental humain multi-étapes
    private Mode mode = Mode.OBJECTIF;
    private Objectif objectif = Objectif.AUCUN;
    private PlanHumain planActuel = PlanHumain.AUCUN;
    private String intention = "découvre les environs";
    private String observationJoueur;
    private long heureObservation;
    private long prochaineObservation;
    private final Set<Long> secteursVisites = new HashSet<>();
    private float capExploration;
    private int secteursExploresDepuisRapport;
    private long dernierSecteur;
    private long debutMode;

    // Repères réellement vus (pour guider le joueur sans halluciner)
    private BlockPos dernierLacVu;
    private BlockPos dernierArbreVu;
    private BlockPos derniereFleurVue;
    private BlockPos dernierCoffreVu;

    // Guidage actif vers un vrai lieu demandé par le joueur
    private BlockPos guideCible;
    private UUID guideJoueur;
    private String guideNom;

    // Gel absolu piloté EXACTEMENT par Cerveau.java
    private boolean ecritureChatActive;
    private long majEcriture;
    private float yawEcriture;
    private float headYawEcriture;
    private float pitchEcriture;
    private float bodyYawEcriture;

    // Attente sociale brève après un message
    private boolean enAttenteReponse;
    private long debutAttenteReponse;

    // États utilitaires
    private final Map<BlockPos, Integer> portillonsOuverts = new HashMap<>();
    private final Map<BlockPos, Long> zonesButin = new HashMap<>();
    private final Map<BlockPos, Long> positionsBloquees = new HashMap<>();
    private boolean combatActif;
    private boolean torcheSortie;
    private boolean arriveeFaite;
    private boolean doitAccueillir = true;
    private int snackTicks;
    private long prochainSnack;
    private long prochainSalutJoueur;
    private long prochainCoupOeil;
    private long prochainBavardageAuto;
    private int ticksDansEau;
    private Vec3 dernierePos = Vec3.ZERO;
    private int ticksBloque;
    private BlockPos cibleCouranteBloc;
    private String activiteActuelle = "arrive dans le monde";

    public NpcEntity(EntityType<? extends NpcEntity> type, Level level) {
        super(type, level);
        this.lookControl = new ControleurRegardHumain(this);
        setPersistenceRequired();
        if (getNavigation() instanceof GroundPathNavigation nav) {
            nav.setCanOpenDoors(true);
            nav.setCanPassDoors(true);
            nav.setCanFloat(true);
        }
        setPathfindingMalus(PathType.WATER, 8.0F);
        setPathfindingMalus(PathType.WATER_BORDER, 2.0F);
        setPathfindingMalus(PathType.LAVA, -1.0F);
        setPathfindingMalus(PathType.DANGER_FIRE, 16.0F);
        setPathfindingMalus(PathType.DAMAGE_FIRE, 16.0F);

        long maintenant = System.currentTimeMillis();
        this.capExploration = (float) (Math.random() * 360.0);
        this.prochaineFleur = maintenant + 18_000L;
        this.prochainBavardageAuto = maintenant + 24_000L + (long) (Math.random() * 14_000L);
        this.debutMode = maintenant;
    }

    public static AttributeSupplier.Builder attributs() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MOVEMENT_SPEED, 0.22)
                .add(Attributes.ATTACK_DAMAGE, 2.0)
                .add(Attributes.FOLLOW_RANGE, 48)
                .add(Attributes.STEP_HEIGHT, 0.6);
    }

    @Override
    public int getMaxHeadXRot() {
        return 55;
    }

    @Override
    public int getMaxHeadYRot() {
        return 65;
    }

    @Override
    public int getHeadRotSpeed() {
        return 16;
    }

    /**
     * Contrôleur de regard humain inspiré de la loi de Fitts :
     * - Délai de réaction humain (2 à 4 ticks) avant d'entamer un nouveau mouvement de souris.
     * - Courbe accélération/décélération souple (jamais linéaire ni robotique).
     * - Léger dépassement (overshoot) et recalage sur les grands virages (> 38°).
     * - Gel strict à 100 % pendant l'écriture dans le chat.
     */
    private final class ControleurRegardHumain extends LookControl {
        private double derniereX = Double.NaN;
        private double derniereY = Double.NaN;
        private double derniereZ = Double.NaN;
        private int delaiReaction;
        private float depassementYaw;
        private float bruitX;
        private float bruitY;
        private float bruitZ;

        ControleurRegardHumain(Mob mob) {
            super(mob);
        }

        @Override
        public void setLookAt(double x, double y, double z, float maxYaw, float maxPitch) {
            if (estEnEcriture()) return;
            boolean nouveau = Double.isNaN(derniereX)
                    || (x - derniereX) * (x - derniereX)
                    + (y - derniereY) * (y - derniereY)
                    + (z - derniereZ) * (z - derniereZ) > 2.25;
            if (nouveau) {
                derniereX = x;
                derniereY = y;
                derniereZ = z;
                delaiReaction = 2 + random.nextInt(3);
                bruitX = (random.nextFloat() - 0.5F) * 0.24F;
                bruitY = (random.nextFloat() - 0.5F) * 0.16F;
                bruitZ = (random.nextFloat() - 0.5F) * 0.24F;
                double dx = x - mob.getX();
                double dz = z - mob.getZ();
                float cibleYaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
                float ecart = Mth.wrapDegrees(cibleYaw - mob.yHeadRot);
                depassementYaw = Math.abs(ecart) > 38.0F
                        ? Math.signum(ecart) * (2.2F + random.nextFloat() * 2.4F)
                        : 0.0F;
            }
            super.setLookAt(x + bruitX, y + bruitY, z + bruitZ, maxYaw, maxPitch);
        }

        @Override
        public void tick() {
            if (estEnEcriture()) {
                return;
            }
            if (this.lookAtCooldown > 0) {
                this.lookAtCooldown--;
                if (delaiReaction > 0) {
                    delaiReaction--;
                    clampHeadRotationToBody();
                    return;
                }
                double dx = this.wantedX - mob.getX();
                double dy = this.wantedY - mob.getEyeY();
                double dz = this.wantedZ - mob.getZ();
                double distHoriz = Math.sqrt(dx * dx + dz * dz);
                if (distHoriz > 1.0E-4) {
                    float cibleYaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F + depassementYaw;
                    float ciblePitch = Mth.clamp((float) (-(Mth.atan2(dy, distHoriz) * (180.0 / Math.PI))), -55.0F, 55.0F);
                    float errYaw = Mth.wrapDegrees(cibleYaw - mob.yHeadRot);
                    float errPitch = ciblePitch - mob.getXRot();
                    // Courbe souple : rapide au milieu, ralentit proprement en approchant de la cible
                    float pasYaw = Mth.clamp(errYaw * 0.34F, -Math.min(this.yMaxRotSpeed, 24.0F), Math.min(this.yMaxRotSpeed, 24.0F));
                    float pasPitch = Mth.clamp(errPitch * 0.32F, -Math.min(this.xMaxRotAngle, 18.0F), Math.min(this.xMaxRotAngle, 18.0F));
                    mob.yHeadRot = mob.yHeadRot + pasYaw;
                    mob.setXRot(Mth.clamp(mob.getXRot() + pasPitch, -55.0F, 55.0F));
                    if (Math.abs(errYaw) < 6.0F) {
                        depassementYaw *= 0.45F;
                    } else {
                        depassementYaw *= 0.88F;
                    }
                }
                clampHeadRotationToBody();
            } else {
                // Retour très doux du regard vers l'horizon quand aucune cible active
                mob.setXRot(Mth.lerp(0.08F, mob.getXRot(), 0.0F));
                clampHeadRotationToBody();
            }
        }
    }

    @Override
    protected BodyRotationControl createBodyControl() {
        return new BodyRotationControl(this) {
            @Override
            public void clientTick() {
                // Gel strict pendant l'écriture dans le chat
                if (estEnEcriture()) {
                    yBodyRotO = yBodyRot;
                    return;
                }
                // Rotation du torse fluide comme un joueur au lieu d'un snap de mob
                double dx = getX() - xo;
                double dz = getZ() - zo;
                if (dx * dx + dz * dz > 0.0004) {
                    float capDeplacement = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
                    yBodyRot = Mth.rotLerp(0.24F, yBodyRot, capDeplacement);
                    yHeadRot = Mth.rotLerp(0.22F, yHeadRot, Mth.clamp(yHeadRot, yBodyRot - 65.0F, yBodyRot + 65.0F));
                } else {
                    float ecart = Mth.wrapDegrees(yHeadRot - yBodyRot);
                    if (Math.abs(ecart) > 36.0F) {
                        yBodyRot = Mth.rotLerp(0.14F, yBodyRot, yHeadRot - Math.signum(ecart) * 26.0F);
                    }
                }
            }
        };
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(APPARENCE, "steve");
        builder.define(EN_ECRITURE, false);
    }

    @Override
    protected void registerGoals() {
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(1, new OpenDoorGoal(this, true));
        goalSelector.addGoal(2, new FuirCreeperGoal());
        goalSelector.addGoal(3, new SortirDeLeauGoal());
        goalSelector.addGoal(4, new AttaquerGoal());
        goalSelector.addGoal(5, new DefendreGoal());
        goalSelector.addGoal(6, new EcrireChatGoal());      // 100 % figée pendant "est en train d'écrire..."
        goalSelector.addGoal(7, new GuiderJoueurGoal());    // amène le joueur à un VRAI repère (lac, arbre, coffre...)
        goalSelector.addGoal(8, new ArriveeJoueurGoal());   // bref arrêt calme au spawn -> objectif immédiat
        goalSelector.addGoal(9, new MinerGoal());           // ordre explicite /pnj miner
        goalSelector.addGoal(10, new RamasserGoal());       // ramasse cadeaux / butin
        goalSelector.addGoal(11, new SuivreGoal());         // ordre explicite /pnj suivre
        goalSelector.addGoal(12, new SocialAttenteGoal());  // attente calme après avoir parlé (0 sneak/saut gratuit)
        goalSelector.addGoal(13, new ObjectifGoal());       // bois -> craft planches, exploration, fleurs, cadeaux
        goalSelector.addGoal(14, new EnnuiGoal());          // ramasse feuilles/herbe/objets en attendant
    }

    public void configurer(String id, Reglages.Perso p) {
        perso = id;
        entityData.set(APPARENCE, p.apparence == null ? "steve" : p.apparence);
        setCustomName(Component.literal(p.nom));
        setCustomNameVisible(true);
        setInvulnerable(true);
        doitAccueillir = true;
        arriveeFaite = false;
        mode = Mode.OBJECTIF;
        objectif = Objectif.AUCUN;
        enregistrerSecteurActuel();
        prochainBavardageAuto = System.currentTimeMillis() + 26_000L;
        NpcLlama.LOG.info("[PNJ-LLAMA] Cerveau Humain v3.0 actif pour {} (skin={})", p.nom, entityData.get(APPARENCE));
    }

    public String getPerso() {
        return perso;
    }

    public String getApparence() {
        return entityData.get(APPARENCE);
    }

    public void suivre(UUID joueur) {
        suit = joueur;
        reste = false;
        guideCible = null;
        if (joueur == null) {
            arreterMouvement();
        }
    }

    public void rester() {
        suit = null;
        reste = true;
        guideCible = null;
        arreterMouvement();
    }

    // ---------- Synchronisation exacte du gel chat (appelée par Cerveau.java) ----------

    public boolean estEnEcriture() {
        return entityData.get(EN_ECRITURE);
    }

    public void definirEcriture(boolean actif) {
        long maintenant = System.currentTimeMillis();
        if (actif) {
            if (combatActif || proie != null || terreAMiner > 0) {
                return;
            }
            if (!ecritureChatActive) {
                yawEcriture = getYRot();
                headYawEcriture = getYHeadRot();
                pitchEcriture = getXRot();
                bodyYawEcriture = yBodyRot;
                ecritureChatActive = true;
            }
            entityData.set(EN_ECRITURE, true);
            majEcriture = maintenant;
            enAttenteReponse = false;
            gesteTicks = 0;
            appliquerGelEcriture();
            changerMode(Mode.SOCIAL);
        } else if (ecritureChatActive) {
            ecritureChatActive = false;
            entityData.set(EN_ECRITURE, false);
            enAttenteReponse = true;
            debutAttenteReponse = maintenant;
            changerMode(Mode.SOCIAL);
        }
    }

    private boolean enTrainDEcrire() {
        if (combatActif || proie != null || terreAMiner > 0) {
            ecritureChatActive = false;
            if (entityData.get(EN_ECRITURE)) entityData.set(EN_ECRITURE, false);
            return false;
        }
        // Sécurité si Cerveau ne rappelle pas (ex: crash serveur llama)
        if (ecritureChatActive && System.currentTimeMillis() - majEcriture > 45_000L) {
            ecritureChatActive = false;
            entityData.set(EN_ECRITURE, false);
            return false;
        }
        return ecritureChatActive;
    }

    private void appliquerGelEcriture() {
        arreterMouvement();
        Vec3 v = getDeltaMovement();
        if (v.x != 0.0 || v.z != 0.0) {
            setDeltaMovement(0.0, v.y, 0.0);
        }
        if (getPose() != Pose.STANDING) {
            setPose(Pose.STANDING);
        }
        setYRot(yawEcriture);
        setYHeadRot(headYawEcriture);
        setXRot(pitchEcriture);
        yBodyRot = bodyYawEcriture;
        yRotO = yawEcriture;
        yHeadRotO = headYawEcriture;
        xRotO = pitchEcriture;
        yBodyRotO = bodyYawEcriture;
    }

    // ---------- Guidage vers un VRAI lieu mémorisé (appelé par Cerveau.java) ----------

    public boolean demandeMontrerLieu(String texte) {
        if (texte == null || texte.isBlank()) return false;
        String t = texte.toLowerCase(Locale.ROOT);
        boolean demande = t.matches("(?s).*(montre|am[èe]ne|emm[èe]ne|condui|guide|viens voir|o[ùu] est|o[ùu] se trouve).*");
        boolean lieu = t.matches("(?s).*(lac|[ée]tang|rivi[èe]re|eau|mer|arbre|for[êe]t|bois|fleur|coffre|[ée]tabli|base|maison|l[àa]-bas|y aller).*");
        return demande && lieu;
    }

    public void montrerLieu(ServerPlayer joueur, String texte) {
        String t = texte.toLowerCase(Locale.ROOT);
        scannerReperesReels();
        BlockPos cible = null;
        String nomLieu = "ce lieu";

        if (t.matches("(?s).*(lac|[ée]tang|rivi[èe]re|eau|mer).*")) {
            nomLieu = "le lac";
            cible = dernierLacVu != null ? dernierLacVu : chercherBordDeLac(36);
            if (cible != null) dernierLacVu = cible;
        } else if (t.matches("(?s).*(arbre|for[êe]t|bois).*")) {
            nomLieu = "un arbre";
            cible = dernierArbreVu != null ? dernierArbreVu : chercherArbreNaturel(28);
            if (cible != null) dernierArbreVu = cible;
        } else if (t.matches("(?s).*fleur.*")) {
            nomLieu = "des fleurs";
            cible = derniereFleurVue != null ? derniereFleurVue : chercherFleurAccessible(24);
            if (cible != null) derniereFleurVue = cible;
        } else if (t.matches("(?s).*(coffre|[ée]tabli|base|maison).*")) {
            nomLieu = "la base";
            cible = dernierCoffreVu != null ? dernierCoffreVu : chercherStationBase(28);
            if (cible != null) dernierCoffreVu = cible;
        } else {
            cible = dernierLacVu != null ? dernierLacVu : dernierCoffreVu != null ? dernierCoffreVu : dernierArbreVu;
            nomLieu = cible == dernierLacVu ? "le lac" : cible == dernierCoffreVu ? "la base" : "un arbre";
        }

        if (cible == null) {
            guideCible = null;
            noter("tu n'as pas encore trouvé " + nomLieu + " dans les environs : dis-le honnêtement sans inventer");
            return;
        }
        abandonner();
        reste = false;
        suit = null;
        enAttenteReponse = false;
        guideCible = cible.immutable();
        guideJoueur = joueur.getUUID();
        guideNom = nomLieu;
        demandeur = joueur.getUUID();
        int dist = (int) Math.round(Math.sqrt(cible.distSqr(blockPosition())));
        activiteActuelle = "guide le joueur vers " + nomLieu + " (" + dist + " blocs)";
        noter("tu es en train de guider le joueur vers " + nomLieu + " (à environ " + dist + " blocs)");
    }

    private void scannerReperesReels() {
        BlockPos moi = blockPosition();
        if (dernierLacVu == null || dernierLacVu.distSqr(moi) > 64 * 64) {
            BlockPos lac = chercherBordDeLac(26);
            if (lac != null) dernierLacVu = lac;
        }
        if (dernierArbreVu == null || !level().getBlockState(dernierArbreVu).is(BlockTags.LOGS) || dernierArbreVu.distSqr(moi) > 48 * 48) {
            BlockPos arbre = chercherArbreNaturel(20);
            if (arbre != null) dernierArbreVu = arbre;
        }
        if (derniereFleurVue == null || !level().getBlockState(derniereFleurVue).is(BlockTags.SMALL_FLOWERS) || derniereFleurVue.distSqr(moi) > 36 * 36) {
            BlockPos fleur = chercherFleurAccessible(16);
            if (fleur != null) derniereFleurVue = fleur;
        }
        if (dernierCoffreVu == null || dernierCoffreVu.distSqr(moi) > 48 * 48) {
            BlockPos st = chercherStationBase(18);
            if (st != null) dernierCoffreVu = st;
        }
    }

    /** Trouve la rive sèche d'une vraie étendue d'eau (>= 4 blocs d'eau voisins, pas une flaque). */
    private BlockPos chercherBordDeLac(int rayon) {
        BlockPos moi = blockPosition();
        BlockPos meilleureRive = null;
        double distMin = Double.MAX_VALUE;
        for (int dx = -rayon; dx <= rayon; dx += 3) {
            for (int dz = -rayon; dz <= rayon; dz += 3) {
                for (int dy = -4; dy <= 3; dy += 2) {
                    BlockPos p = moi.offset(dx, dy, dz);
                    if (!level().getFluidState(p).is(FluidTags.WATER)) continue;
                    int eauVoisine = 0;
                    for (int ox = -1; ox <= 1; ox++) {
                        for (int oz = -1; oz <= 1; oz++) {
                            if (level().getFluidState(p.offset(ox, 0, oz)).is(FluidTags.WATER)) {
                                eauVoisine++;
                            }
                        }
                    }
                    if (eauVoisine < 4) continue;
                    // Cherche un bloc sec juste sur la berge
                    for (int ox = -3; ox <= 3; ox += 2) {
                        for (int oz = -3; oz <= 3; oz += 2) {
                            BlockPos rive = p.offset(ox, 1, oz);
                            if (estTerreFerme(rive)) {
                                double d = rive.distSqr(moi);
                                if (d < distMin) {
                                    meilleureRive = rive.immutable();
                                    distMin = d;
                                }
                            }
                        }
                    }
                }
            }
        }
        return meilleureRive;
    }

    private String directionVers(BlockPos cible) {
        double dx = cible.getX() - getX();
        double dz = cible.getZ() - getZ();
        String ns = Math.abs(dz) > 3 ? (dz < 0 ? "nord" : "sud") : "";
        String eo = Math.abs(dx) > 3 ? (dx > 0 ? "est" : "ouest") : "";
        if (!ns.isEmpty() && !eo.isEmpty()) return ns + "-" + eo;
        return ns + eo;
    }

    private String decrireVuesReelles() {
        List<String> vues = new ArrayList<>();
        BlockPos moi = blockPosition();
        if (dernierLacVu != null) {
            int d = (int) Math.round(Math.sqrt(dernierLacVu.distSqr(moi)));
            vues.add("lac à " + d + " blocs " + directionVers(dernierLacVu));
        } else {
            vues.add("aucun lac vu autour");
        }
        if (dernierArbreVu != null) {
            int d = (int) Math.round(Math.sqrt(dernierArbreVu.distSqr(moi)));
            vues.add("arbre à " + d + " blocs");
        }
        if (dernierCoffreVu != null) {
            int d = (int) Math.round(Math.sqrt(dernierCoffreVu.distSqr(moi)));
            vues.add("base/coffre à " + d + " blocs");
        }
        return String.join(", ", vues);
    }

    // ---------- Helpers de modes & navigation ----------

    private void changerMode(Mode nouveau) {
        if (mode != nouveau) {
            mode = nouveau;
            debutMode = System.currentTimeMillis();
        }
    }

    private long cleSecteur(int blockX, int blockZ) {
        long sx = blockX >> 4;
        long sz = blockZ >> 4;
        return (sx << 32) ^ (sz & 0xFFFFFFFFL);
    }

    private boolean enregistrerSecteurActuel() {
        long cle = cleSecteur(blockPosition().getX(), blockPosition().getZ());
        if (cle == dernierSecteur) return false;
        dernierSecteur = cle;
        boolean nouveau = secteursVisites.add(cle);
        if (nouveau) secteursExploresDepuisRapport++;
        return nouveau;
    }

    private void arreterMouvement() {
        getNavigation().stop();
        getMoveControl().setWantedPosition(getX(), getY(), getZ(), 0.0);
        setZza(0.0F);
        setXxa(0.0F);
        setSprinting(false);
    }

    private boolean allerVers(double x, double y, double z, double vitesse) {
        return allerVers(x, y, z, vitesse, 0);
    }

    /** distanceArret=1 indispensable pour les blocs solides (bûche, établi, coffre). */
    private boolean allerVers(double x, double y, double z, double vitesse, int distanceArret) {
        BlockPos pos = BlockPos.containing(x, y, z);
        if (estPositionBloquee(pos)) return false;
        Path chemin = getNavigation().createPath(pos, distanceArret);
        if (chemin == null || !chemin.canReach()) return false;
        cibleCouranteBloc = pos.immutable();
        return getNavigation().moveTo(chemin, vitesse);
    }

    private boolean estPositionBloquee(BlockPos pos) {
        Long expire = positionsBloquees.get(pos);
        if (expire == null) return false;
        if (System.currentTimeMillis() >= expire) {
            positionsBloquees.remove(pos);
            return false;
        }
        return true;
    }

    private void bloquerPositionCourante(long dureeMs) {
        if (cibleCouranteBloc != null) {
            positionsBloquees.put(cibleCouranteBloc, System.currentTimeMillis() + dureeMs);
            cibleCouranteBloc = null;
        }
    }

    private boolean estTerreFerme(BlockPos pieds) {
        BlockState sol = level().getBlockState(pieds.below());
        BlockState corp = level().getBlockState(pieds);
        BlockState tete = level().getBlockState(pieds.above());
        return sol.blocksMotion()
                && sol.getFluidState().isEmpty()
                && !sol.is(Blocks.MAGMA_BLOCK)
                && !sol.is(Blocks.CACTUS)
                && !sol.is(Blocks.CAMPFIRE)
                && !sol.is(Blocks.SOUL_CAMPFIRE)
                && corp.getFluidState().isEmpty()
                && !corp.blocksMotion()
                && tete.getFluidState().isEmpty()
                && !tete.blocksMotion();
    }

    private boolean estBucheNaturelle(BlockPos pos) {
        BlockState etat = level().getBlockState(pos);
        if (!etat.is(BlockTags.LOGS)) return false;
        for (BlockPos p : BlockPos.betweenClosed(pos.offset(-2, -1, -2), pos.offset(2, 2, 2))) {
            BlockState voisin = level().getBlockState(p);
            if (voisin.is(BlockTags.PLANKS) || voisin.is(BlockTags.DOORS) || voisin.is(BlockTags.BEDS)
                    || voisin.is(Blocks.CHEST) || voisin.is(Blocks.CRAFTING_TABLE) || voisin.is(Blocks.FURNACE)
                    || voisin.is(Blocks.LANTERN) || voisin.is(Blocks.TORCH) || voisin.is(Blocks.GLASS)
                    || voisin.is(Blocks.COBBLESTONE) || voisin.is(Blocks.STONE_BRICKS)) {
                return false;
            }
        }
        for (int dy = 1; dy <= 7; dy++) {
            BlockState haut = level().getBlockState(pos.above(dy));
            if (haut.is(BlockTags.LEAVES)) return true;
            if (!haut.is(BlockTags.LOGS)) break;
        }
        return level().getBlockState(pos.above()).is(BlockTags.LOGS);
    }

    private BlockPos chercherArbreNaturel(int rayon) {
        BlockPos moi = blockPosition();
        BlockPos meilleur = null;
        double distMin = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -2, -rayon), moi.offset(rayon, 4, rayon))) {
            if (estPositionBloquee(p) || !estBucheNaturelle(p)) continue;
            BlockState bas = level().getBlockState(p.below());
            if (!bas.is(BlockTags.DIRT) && !bas.is(BlockTags.LOGS)) continue;
            double d = p.distSqr(moi);
            if (d < distMin && d > 4) {
                Path chemin = getNavigation().createPath(p, 1);
                if (chemin != null && chemin.canReach()) {
                    meilleur = p.immutable();
                    distMin = d;
                }
            }
        }
        return meilleur;
    }

    private BlockPos chercherFleurAccessible(int rayon) {
        BlockPos moi = blockPosition();
        BlockPos meilleur = null;
        double distMin = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -2, -rayon), moi.offset(rayon, 2, rayon))) {
            BlockState etat = level().getBlockState(p);
            if (etat.is(BlockTags.SMALL_FLOWERS) && !etat.is(Blocks.WITHER_ROSE) && !estPositionBloquee(p)) {
                double d = p.distSqr(moi);
                if (d < distMin) {
                    Path chemin = getNavigation().createPath(p, 0);
                    if (chemin != null && chemin.canReach()) {
                        meilleur = p.immutable();
                        distMin = d;
                    }
                }
            }
        }
        return meilleur;
    }

    private BlockPos chercherBloc(Block type, int rayon) {
        BlockPos moi = blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -2, -rayon), moi.offset(rayon, 2, rayon))) {
            if (level().getBlockState(p).is(type) && !estPositionBloquee(p)) {
                Path chemin = getNavigation().createPath(p, 1);
                if (chemin != null && chemin.canReach()) return p.immutable();
            }
        }
        return null;
    }

    private BlockPos chercherStationBase(int rayon) {
        BlockPos moi = blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -2, -rayon), moi.offset(rayon, 2, rayon))) {
            if (estPositionBloquee(p)) continue;
            BlockState s = level().getBlockState(p);
            if (s.is(Blocks.CHEST) || s.is(Blocks.BARREL) || s.is(Blocks.FURNACE)
                    || s.is(Blocks.BLAST_FURNACE) || s.is(Blocks.SMOKER) || s.is(Blocks.CRAFTING_TABLE)) {
                Path chemin = getNavigation().createPath(p, 1);
                if (chemin != null && chemin.canReach()) return p.immutable();
            }
        }
        return null;
    }

    private int compterItemTag(Container c, net.minecraft.tags.TagKey<net.minecraft.world.item.Item> tag) {
        int total = 0;
        for (int i = 0; i < c.getContainerSize(); i++) {
            ItemStack s = c.getItem(i);
            if (!s.isEmpty() && s.is(tag)) total += s.getCount();
        }
        return total;
    }

    private ItemStack planchesPourBuche(ItemStack buche) {
        if (buche.is(Items.SPRUCE_LOG) || buche.is(Items.STRIPPED_SPRUCE_LOG)) return new ItemStack(Items.SPRUCE_PLANKS, 4);
        if (buche.is(Items.BIRCH_LOG) || buche.is(Items.STRIPPED_BIRCH_LOG)) return new ItemStack(Items.BIRCH_PLANKS, 4);
        if (buche.is(Items.JUNGLE_LOG) || buche.is(Items.STRIPPED_JUNGLE_LOG)) return new ItemStack(Items.JUNGLE_PLANKS, 4);
        if (buche.is(Items.ACACIA_LOG) || buche.is(Items.STRIPPED_ACACIA_LOG)) return new ItemStack(Items.ACACIA_PLANKS, 4);
        if (buche.is(Items.DARK_OAK_LOG) || buche.is(Items.STRIPPED_DARK_OAK_LOG)) return new ItemStack(Items.DARK_OAK_PLANKS, 4);
        if (buche.is(Items.MANGROVE_LOG) || buche.is(Items.STRIPPED_MANGROVE_LOG)) return new ItemStack(Items.MANGROVE_PLANKS, 4);
        if (buche.is(Items.CHERRY_LOG) || buche.is(Items.STRIPPED_CHERRY_LOG)) return new ItemStack(Items.CHERRY_PLANKS, 4);
        return new ItemStack(Items.OAK_PLANKS, 4);
    }

    // ---------- Le sac ----------

    @Override
    protected InteractionResult mobInteract(Player joueur, InteractionHand main) {
        if (main != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
        arreterMouvement();
        if (!ecritureChatActive) getLookControl().setLookAt(joueur.getEyePosition());
        if (estSukuna()) {
            if (!level().isClientSide()) {
                joueur.displayClientMessage(Component.literal("Sukuna ne te laisse pas fouiller dans ses affaires."), true);
            }
            return InteractionResult.sidedSuccess(level().isClientSide());
        }
        if (!level().isClientSide()) {
            joueur.openMenu(new SimpleMenuProvider(
                    (id, inventaire, p) -> ChestMenu.threeRows(id, inventaire, sac),
                    Component.literal("Sac de " + getName().getString())));
        }
        return InteractionResult.sidedSuccess(level().isClientSide());
    }

    public void lacherSac() {
        for (int i = 0; i < sac.getContainerSize(); i++) {
            ItemStack pile = sac.removeItemNoUpdate(i);
            if (!pile.isEmpty()) Containers.dropItemStack(level(), getX(), getY(), getZ(), pile);
        }
        for (int i = 0; i < cadeaux.getContainerSize(); i++) {
            ItemStack pile = cadeaux.removeItemNoUpdate(i);
            if (!pile.isEmpty()) Containers.dropItemStack(level(), getX(), getY(), getZ(), pile);
        }
    }

    @Override
    protected void dropEquipment() {
        super.dropEquipment();
        lacherSac();
    }

    private String contenuSac() {
        Map<String, Integer> total = new LinkedHashMap<>();
        for (int i = 0; i < sac.getContainerSize(); i++) {
            ItemStack pile = sac.getItem(i);
            if (!pile.isEmpty()) total.merge(pile.getHoverName().getString(), pile.getCount(), Integer::sum);
        }
        if (total.isEmpty()) return "vide (mains nues, aucune arme ni bouclier)";
        return String.join(", ", total.entrySet().stream().limit(8)
                .map(e -> e.getValue() + " x " + e.getKey()).toList());
    }

    public void rendre(ServerPlayer joueur, String texte) {
        if (distanceToSqr(joueur) > 16 * 16) {
            noter("tu es trop loin pour lui donner quoi que ce soit");
            return;
        }
        String t = texte.toLowerCase(Locale.ROOT);
        List<Integer> nommes = new ArrayList<>();
        List<Integer> tous = new ArrayList<>();
        for (int i = 0; i < sac.getContainerSize(); i++) {
            ItemStack pile = sac.getItem(i);
            if (pile.isEmpty()) continue;
            tous.add(i);
            if (t.contains(pile.getHoverName().getString().toLowerCase(Locale.ROOT))) nommes.add(i);
        }
        boolean toutDemande = t.matches("(?s).*(tout|affaires|stuff|sac|trucs|choses|[çc]a|rends[- ]les|donne[- ]les).*")
                || t.matches("(?s).*(rends?|redonne)[- ](moi|nous)\\W*");
        List<Integer> aRendre = !nommes.isEmpty() ? nommes : toutDemande ? tous : List.of();
        if (aRendre.isEmpty()) {
            noter(tous.isEmpty() ? "ton sac est vide, tu n'as rien à donner" : "tu n'as pas donné : tu n'as pas trouvé ça dans ton sac");
            return;
        }
        for (int i : aRendre) {
            ItemStack pile = sac.removeItemNoUpdate(i);
            joueur.getInventory().add(pile);
            if (!pile.isEmpty()) joueur.drop(pile, false);
        }
        sac.setChanged();
        arreterMouvement();
        getLookControl().setLookAt(joueur.getEyePosition());
        swing(InteractionHand.MAIN_HAND);
        noter("tu viens de lui donner ce qu'il demandait");
    }

    private boolean offert(ItemEntity objet) {
        if (!objet.isAlive() || !sac.canAddItem(objet.getItem())) return false;
        if (objet.getOwner() instanceof Player) return !estSukuna() || precieux(objet.getItem());
        if (!zonesButin.isEmpty()) {
            long maintenant = System.currentTimeMillis();
            for (Map.Entry<BlockPos, Long> e : zonesButin.entrySet()) {
                if (e.getValue() > maintenant && e.getKey().distToCenterSqr(objet.position()) <= 16.0) return true;
            }
        }
        return mode == Mode.ENNUI;
    }

    private void ramasser() {
        long maintenant = System.currentTimeMillis();
        zonesButin.entrySet().removeIf(e -> e.getValue() <= maintenant);
        for (ItemEntity objet : level().getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(1.8, 1.0, 1.8),
                o -> offert(o) && !o.hasPickUpDelay())) {
            ItemStack pile = objet.getItem();
            int avant = pile.getCount();
            boolean etaitCadeau = objet.getOwner() instanceof Player;
            UUID donneur = objet.getOwner() == null ? null : objet.getOwner().getUUID();
            ItemStack resteSac = sac.addItem(pile.copy());
            take(objet, avant - resteSac.getCount());
            if (resteSac.isEmpty()) objet.discard();
            else objet.setItem(resteSac);
            if (etaitCadeau && estSukuna() && donneur != null) {
                faveurs = Math.min(3, faveurs + 1);
                demandeur = donneur;
                terminer("il vient de te faire un cadeau de valeur : tu acceptes sa prochaine demande",
                        "a accepté un cadeau.");
            }
        }
    }

    // ---------- Les ordres ----------

    public void abandonner() {
        proie = null;
        chasse = false;
        terreAMiner = 0;
        guideCible = null;
        arreterMouvement();
    }

    public void attaquer(ServerPlayer joueur, String texte) {
        abandonner();
        demandeur = joueur.getUUID();
        Mob choix = choisirCible(joueur, texte);
        if (choix == null) noter("il n'y a rien à attaquer près de vous");
        else {
            resultat = null;
            proie = choix;
        }
    }

    private Mob choisirCible(ServerPlayer joueur, String texte) {
        String t = texte.toLowerCase(Locale.ROOT);
        List<Mob> cibles = level().getEntitiesOfClass(Mob.class, joueur.getBoundingBox().inflate(16), this::attaquable);
        Comparator<Mob> proche = Comparator.comparingDouble(joueur::distanceToSqr);
        Mob choix = cibles.stream()
                .filter(m -> t.contains(m.getName().getString().toLowerCase(Locale.ROOT)))
                .min(proche).orElse(null);
        if (choix == null) {
            Vec3 yeux = joueur.getEyePosition();
            Vec3 regard = joueur.getLookAngle();
            double meilleur = 0.95;
            for (Mob m : cibles) {
                double dot = regard.dot(m.getBoundingBox().getCenter().subtract(yeux).normalize());
                if (dot > meilleur) {
                    meilleur = dot;
                    choix = m;
                }
            }
        }
        if (choix == null) {
            choix = cibles.stream().filter(m -> m instanceof Enemy).min(proche)
                    .orElseGet(() -> cibles.stream().min(proche).orElse(null));
        }
        return choix;
    }

    private boolean attaquable(Mob m) {
        return m.isAlive() && !(m instanceof NpcEntity) && !(m instanceof AbstractVillager) && !m.hasCustomName()
                && !(m instanceof TamableAnimal a && a.isTame())
                && !(m instanceof AbstractHorse h && h.isTamed());
    }

    public void miner(ServerPlayer joueur) {
        abandonner();
        demandeur = joueur.getUUID();
        resultat = null;
        terreAMiner = TERRE_VOULUE;
        hauteurDepart = blockPosition().getY();
    }

    private void noter(String quoi) {
        resultat = quoi;
        heureResultat = System.currentTimeMillis();
    }

    private void terminer(String pourLui, String pourLeSalon) {
        noter(pourLui);
        compteRendu = getName().getString() + " " + pourLeSalon;
        essaisCompteRendu = 0;
    }

    public String etat() {
        String arme = getMainHandItem().isEmpty() ? "mains nues" : getMainHandItem().getHoverName().getString();
        String action;
        if (proie != null) {
            action = "tu combats " + proie.getName().getString() + " (" + arme + ")";
        } else if (terreAMiner > 0) {
            action = "tu mines de la terre (" + (TERRE_VOULUE - terreAMiner) + "/" + TERRE_VOULUE + ")";
        } else if (guideCible != null) {
            action = "tu guides le joueur vers " + guideNom + " (réellement vu)";
        } else if (suit != null) {
            action = "tu suis le joueur parce qu'il te l'a demandé";
        } else if (reste) {
            action = "tu restes sur place";
        } else {
            action = "mode " + mode.name().toLowerCase(Locale.ROOT)
                    + " (" + activiteActuelle + ", secteurs explorés : " + secteursVisites.size() + ")";
        }
        action += " ; intention : " + intention;
        if (observationJoueur != null && System.currentTimeMillis() - heureObservation < 25_000L) {
            action += " ; tu as remarqué : " + observationJoueur;
        }
        action += " ; lieux réellement vus : " + decrireVuesReelles();
        if (estFemme()) {
            action += " ; personnalité : tu es yandere, douce, tu complimentes le joueur avec tendresse sans jamais l'insulter ni être sarcastique";
        }
        if (resultat != null && System.currentTimeMillis() - heureResultat < 30_000L) {
            action += " ; " + resultat;
        }
        return action + " ; dans ton sac : " + contenuSac();
    }

    private void envoyerCompteRendu() {
        ServerPlayer j = demandeur == null ? null : ((ServerLevel) level()).getServer().getPlayerList().getPlayer(demandeur);
        if (j == null || ++essaisCompteRendu > 30
                || Cerveau.evenement(j.server, j, this, compteRendu, "Voici ce qui vient vraiment de se passer. " + resultat + ".", false)) {
            compteRendu = null;
        }
    }

    private void parlerSpontanement() {
        long maintenant = System.currentTimeMillis();
        if (maintenant < prochainBavardageAuto || compteRendu != null || combatActif
                || proie != null || terreAMiner > 0 || !arriveeFaite || ecritureChatActive || guideCible != null) {
            return;
        }
        Player p = level().getNearestPlayer(this, 24);
        if (!(p instanceof ServerPlayer sp) || sp.isSpectator()) return;
        int buches = compterItemTag(sac, ItemTags.LOGS);
        int planches = compterItemTag(sac, ItemTags.PLANKS);
        int fleurs = compterFleurs(cadeaux);
        String consigne;
        if (secteursExploresDepuisRapport >= 3) {
            consigne = "Tu viens d'explorer " + secteursExploresDepuisRapport + " nouveaux secteurs réels. "
                    + "Lieux vraiment vus : " + decrireVuesReelles() + ". Mentionne seulement ce que tu as vraiment vu (1 phrase courte).";
            secteursExploresDepuisRapport = 0;
        } else if (estFemme() && fleurs > 0) {
            consigne = "Tu as cueilli " + fleurs + " fleur(s) pour " + sp.getGameProfile().getName()
                    + ". Fais-lui une remarque douce et yandere (1 phrase courte).";
        } else if (buches > 0 || planches > 0) {
            consigne = "Tu as récolté " + buches + " bûches et " + planches + " planches. Parle-en simplement (1 phrase courte).";
        } else {
            return; // Ne parle pas juste pour combler avec du vent qui invente des lieux !
        }
        if (Cerveau.evenement(sp.server, sp, this, null, consigne, true)) {
            prochainBavardageAuto = maintenant + 40_000L + random.nextInt(25_000);
        } else {
            prochainBavardageAuto = maintenant + 15_000L;
        }
    }

    // ---------- Les caractères ----------

    private boolean estFemme() { return perso.equals("femme"); }
    private boolean estSukuna() { return perso.equals("sukuna"); }

    public boolean obeit(ServerPlayer joueur, String texte, int ordre, boolean attaque, boolean rends) {
        if (!estSukuna()) return true;
        if (!rends) {
            if (attaque && choisirCible(joueur, texte) instanceof Enemy) {
                noter("tu acceptes : ça fera un bon combat");
                return true;
            }
            if (faveurs > 0) {
                faveurs--;
                if (ordre != 0) finOrdre = System.currentTimeMillis() + 120_000L;
                noter("tu acceptes cette fois, parce qu'il t'a fait un cadeau");
                return true;
            }
        }
        noter("tu as refusé sa demande : tu ne lui obéis pas");
        return false;
    }

    private void vieDeFemme() {
        if (reste || proie != null || terreAMiner > 0 || guideCible != null) return;
        Player j = suit != null ? level().getPlayerByUUID(suit) : level().getNearestPlayer(this, 32);
        if (!(j instanceof ServerPlayer sp) || sp.isSpectator()) return;
        long maintenant = System.currentTimeMillis();
        boolean faim = sp.getFoodData().getFoodLevel() <= 14 && !sp.isCreative();
        if (faim && maintenant >= prochaineChasse && !contient(cadeaux, NpcEntity::bonneNourriture)
                && !contient(sac, NpcEntity::bonneNourriture)) {
            prochaineChasse = maintenant + 25_000L;
            Mob gibier = gibier();
            if (gibier != null) {
                proie = gibier;
                chasse = true;
                demandeur = sp.getUUID();
            }
        }
    }

    private void vieDeSukuna() {
        long maintenant = System.currentTimeMillis();
        if (finOrdre > 0 && maintenant > finOrdre) {
            finOrdre = 0; suit = null; reste = false;
            noter("tu en as assez d'obéir, tu repars faire tes affaires");
        }
        if (reste || proie != null || terreAMiner > 0 || guideCible != null || maintenant < prochaineChasse) return;
        prochaineChasse = maintenant + 3_000L;
        Mob cible = level().getEntitiesOfClass(Mob.class, getBoundingBox().inflate(16, 6, 16),
                        m -> monstreAChasser(m) && hasLineOfSight(m))
                .stream().min(Comparator.comparingDouble(this::distanceToSqr)).orElse(null);
        if (cible == null && suit == null && maintenant >= prochainGibier) {
            prochainGibier = maintenant + 60_000L;
            cible = gibier();
        }
        if (cible != null) {
            proie = cible;
            chasse = true;
        }
    }

    private boolean monstreAChasser(Mob m) {
        return m instanceof Enemy && !(m instanceof Creeper) && !(m instanceof NeutralMob)
                && !(m instanceof AbstractPiglin) && attaquable(m);
    }

    private Mob gibier() {
        List<Animal> animaux = level().getEntitiesOfClass(Animal.class, getBoundingBox().inflate(16, 5, 16),
                m -> (m instanceof Cow || m instanceof Pig || m instanceof Sheep) && !m.isBaby() && attaquable(m));
        return animaux.stream()
                .filter(m -> animaux.stream().filter(a -> a.getClass() == m.getClass()).count() >= 3)
                .min(Comparator.comparingDouble(this::distanceToSqr)).orElse(null);
    }

    private void apresChasse(Mob mort) {
        zonesButin.put(mort.blockPosition().immutable(), System.currentTimeMillis() + 8_000L);
        if (estFemme()) {
            for (ItemEntity objet : level().getEntitiesOfClass(ItemEntity.class, mort.getBoundingBox().inflate(2.5),
                    o -> o.isAlive() && bonneNourriture(o.getItem()))) {
                ItemStack resteSac = cadeaux.addItem(objet.getItem().copy());
                if (resteSac.isEmpty()) objet.discard();
                else objet.setItem(resteSac);
            }
        } else if (estSukuna() && System.currentTimeMillis() >= prochaineVantardise) {
            Player proche = level().getNearestPlayer(this, 24);
            if (proche != null) {
                prochaineVantardise = System.currentTimeMillis() + 90_000L;
                demandeur = proche.getUUID();
                String nom = mort.getName().getString();
                terminer("tu viens de tuer " + nom + " de ton propre chef", "vient de tuer " + nom + " tout seul.");
            }
        }
    }

    private void offrir(ServerPlayer j, ItemStack pile) {
        String quoi = pile.getCount() + " x " + pile.getHoverName().getString();
        Vec3 vers = j.getEyePosition().subtract(getEyePosition()).normalize().scale(0.24);
        ItemEntity cadeau = new ItemEntity(level(), getX(), getEyeY() - 0.25, getZ(), pile, vers.x, 0.20, vers.z);
        cadeau.setDefaultPickUpDelay();
        level().addFreshEntity(cadeau);
        arreterMouvement();
        getLookControl().setLookAt(j.getEyePosition());
        swing(InteractionHand.MAIN_HAND);
        demandeur = j.getUUID();
        terminer("tu viens de lui offrir " + quoi + " avec affection",
                "vient d'offrir " + quoi + " à " + j.getGameProfile().getName() + ".");
        enAttenteReponse = true;
        debutAttenteReponse = System.currentTimeMillis();
        changerMode(Mode.SOCIAL);
        prochainBavardageAuto = System.currentTimeMillis() + 35_000L;
    }

    private int compterFleurs(Container c) {
        int total = 0;
        for (int i = 0; i < c.getContainerSize(); i++) {
            ItemStack s = c.getItem(i);
            if (!s.isEmpty() && !bonneNourriture(s)) total += s.getCount();
        }
        return total;
    }

    private static boolean precieux(ItemStack s) {
        return s.is(Items.DIAMOND) || s.is(Items.EMERALD) || s.is(Items.GOLD_INGOT) || s.is(Items.NETHERITE_INGOT)
                || s.is(Items.GOLDEN_APPLE) || s.is(Items.DIAMOND_BLOCK) || s.is(Items.EMERALD_BLOCK);
    }

    private static boolean bonneNourriture(ItemStack s) {
        FoodProperties f = s.get(DataComponents.FOOD);
        return f != null && f.effects().isEmpty();
    }

    private static boolean contient(Container c, Predicate<ItemStack> voulu) {
        for (int i = 0; i < c.getContainerSize(); i++) {
            if (!c.getItem(i).isEmpty() && voulu.test(c.getItem(i))) return true;
        }
        return false;
    }

    private static ItemStack prendre(SimpleContainer c, Predicate<ItemStack> voulu, int combien) {
        for (int i = 0; i < c.getContainerSize(); i++) {
            ItemStack pile = c.getItem(i);
            if (!pile.isEmpty() && voulu.test(pile)) {
                ItemStack pris = pile.split(combien);
                c.setChanged();
                return pris;
            }
        }
        return ItemStack.EMPTY;
    }

    // ---------- Équipement RÉEL du sac ----------

    private ItemStack choisirMeilleureArmeReelle() {
        ItemStack meilleure = ItemStack.EMPTY;
        int meilleurScore = 0;
        for (int i = 0; i < sac.getContainerSize(); i++) {
            ItemStack s = sac.getItem(i);
            int score = scoreArme(s);
            if (score > meilleurScore) {
                meilleurScore = score;
                meilleure = s.copy();
                meilleure.setCount(1);
            }
        }
        return meilleure;
    }

    private ItemStack trouverBouclierReel() {
        for (int i = 0; i < sac.getContainerSize(); i++) {
            ItemStack s = sac.getItem(i);
            if (s.is(Items.SHIELD)) {
                ItemStack copie = s.copy();
                copie.setCount(1);
                return copie;
            }
        }
        return ItemStack.EMPTY;
    }

    private static int scoreArme(ItemStack s) {
        if (s.isEmpty()) return 0;
        if (s.is(Items.NETHERITE_SWORD)) return 100;
        if (s.is(Items.DIAMOND_SWORD)) return 90;
        if (s.is(Items.NETHERITE_AXE)) return 85;
        if (s.is(Items.IRON_SWORD)) return 80;
        if (s.is(Items.DIAMOND_AXE)) return 75;
        if (s.is(Items.STONE_SWORD)) return 60;
        if (s.is(Items.IRON_AXE)) return 58;
        if (s.is(Items.GOLDEN_SWORD)) return 50;
        if (s.is(Items.WOODEN_SWORD)) return 40;
        if (s.is(ItemTags.SWORDS)) return 65;
        if (s.is(ItemTags.AXES)) return 45;
        return 0;
    }

    private float degatsReels(ItemStack s) {
        if (s.is(Items.NETHERITE_SWORD)) return 8.0F;
        if (s.is(Items.NETHERITE_AXE)) return 10.0F;
        if (s.is(Items.DIAMOND_SWORD)) return 7.0F;
        if (s.is(Items.DIAMOND_AXE)) return 9.0F;
        if (s.is(Items.IRON_SWORD)) return 6.0F;
        if (s.is(Items.IRON_AXE)) return 9.0F;
        if (s.is(Items.STONE_SWORD)) return 5.0F;
        if (s.is(Items.STONE_AXE)) return 9.0F;
        if (s.is(Items.GOLDEN_SWORD)) return 4.0F;
        if (s.is(Items.WOODEN_SWORD)) return 4.0F;
        if (s.is(ItemTags.SWORDS)) return 5.0F;
        if (s.is(ItemTags.AXES)) return 7.0F;
        return 1.5F;
    }

    private ItemStack choisirOutilReelPour(BlockState etat) {
        Predicate<ItemStack> filtre;
        if (etat.is(BlockTags.MINEABLE_WITH_PICKAXE)) filtre = s -> s.is(ItemTags.PICKAXES);
        else if (etat.is(BlockTags.MINEABLE_WITH_AXE)) filtre = s -> s.is(ItemTags.AXES);
        else filtre = s -> s.is(ItemTags.SHOVELS);
        for (int i = 0; i < sac.getContainerSize(); i++) {
            ItemStack s = sac.getItem(i);
            if (!s.isEmpty() && filtre.test(s)) {
                ItemStack copie = s.copy();
                copie.setCount(1);
                return copie;
            }
        }
        return ItemStack.EMPTY;
    }

    private ItemStack trouverTorcheReelle() {
        for (int i = 0; i < sac.getContainerSize(); i++) {
            ItemStack s = sac.getItem(i);
            if (s.is(Items.TORCH)) {
                ItemStack copie = s.copy();
                copie.setCount(1);
                return copie;
            }
        }
        return ItemStack.EMPTY;
    }

    private static boolean estTireur(Mob m) {
        return m instanceof AbstractSkeleton || m instanceof Pillager || m instanceof Witch || m instanceof Blaze;
    }

    private void frapperCommeJoueur(Mob cible, boolean enSprint) {
        if (!(level() instanceof ServerLevel monde)) return;
        swing(InteractionHand.MAIN_HAND);
        ItemStack arme = getMainHandItem();
        boolean aEpee = arme.is(ItemTags.SWORDS);
        boolean critique = !onGround() && getDeltaMovement().y < -0.04 && !isInWater() && !onClimbable();
        float degats = degatsReels(arme);
        if (critique) {
            cible.hurt(damageSources().mobAttack(this), degats * 1.45F);
            cible.knockback(0.32, getX() - cible.getX(), getZ() - cible.getZ());
            monde.sendParticles(ParticleTypes.CRIT,
                    cible.getX(), cible.getY() + cible.getBbHeight() * 0.65, cible.getZ(),
                    8, 0.25, 0.25, 0.25, 0.14);
            playSound(SoundEvents.PLAYER_ATTACK_CRIT, 0.85F, 1.0F);
        } else if (enSprint) {
            cible.hurt(damageSources().mobAttack(this), degats);
            cible.knockback(0.45, getX() - cible.getX(), getZ() - cible.getZ());
            playSound(SoundEvents.PLAYER_ATTACK_KNOCKBACK, 0.85F, 1.0F);
            setSprinting(false);
        } else {
            cible.hurt(damageSources().mobAttack(this), degats);
            cible.knockback(0.26, getX() - cible.getX(), getZ() - cible.getZ());
            if (aEpee && distanceToSqr(cible) < 9.0) {
                Vec3 dir = cible.position().subtract(position()).normalize();
                monde.sendParticles(ParticleTypes.SWEEP_ATTACK,
                        getX() + dir.x * 1.1, getY() + 1.0, getZ() + dir.z * 1.1,
                        1, 0.0, 0.0, 0.0, 0.0);
                playSound(SoundEvents.PLAYER_ATTACK_SWEEP, 0.65F, 1.0F);
            } else {
                playSound(SoundEvents.PLAYER_ATTACK_STRONG, 0.75F, 1.0F);
            }
        }
    }

    // ---------- Physique & regard naturel ----------

    private void antiBlocage() {
        if (getNavigation().isDone() || isCrouching() || ecritureChatActive || isInWater()) {
            ticksBloque = 0;
            dernierePos = position();
            return;
        }
        double dist = position().distanceToSqr(dernierePos);
        dernierePos = position();
        if (dist < 0.16) {
            ticksBloque += 20;
            if (ticksBloque >= 40) {
                bloquerPositionCourante(30_000L);
                arreterMouvement();
                ticksBloque = 0;
            }
        } else {
            ticksBloque = 0;
        }
    }

    private void gererPortillons() {
        if (ecritureChatActive) return;
        if (!getNavigation().isDone() || getDeltaMovement().horizontalDistanceSqr() > 0.002) {
            BlockPos[] proches = { blockPosition(), blockPosition().relative(getDirection()) };
            for (BlockPos pos : proches) {
                BlockState etat = level().getBlockState(pos);
                if (etat.getBlock() instanceof FenceGateBlock && !etat.getValue(FenceGateBlock.OPEN)) {
                    level().setBlock(pos, etat.setValue(FenceGateBlock.OPEN, true), 10);
                    level().gameEvent(this, GameEvent.BLOCK_OPEN, pos);
                    swing(InteractionHand.MAIN_HAND);
                    portillonsOuverts.put(pos.immutable(), 40);
                }
            }
        }
        Iterator<Map.Entry<BlockPos, Integer>> it = portillonsOuverts.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BlockPos, Integer> e = it.next();
            int restant = e.getValue() - 1;
            if (restant <= 0 && e.getKey().distToCenterSqr(position()) > 2.8) {
                BlockState etat = level().getBlockState(e.getKey());
                if (etat.getBlock() instanceof FenceGateBlock && etat.getValue(FenceGateBlock.OPEN)) {
                    level().setBlock(e.getKey(), etat.setValue(FenceGateBlock.OPEN, false), 10);
                    level().gameEvent(this, GameEvent.BLOCK_CLOSE, e.getKey());
                }
                it.remove();
            } else {
                e.setValue(restant);
            }
        }
    }

    private void gererTorche() {
        if (combatActif || snackTicks > 0 || isUsingItem() || ecritureChatActive) return;
        boolean sombre = level().getMaxLocalRawBrightness(blockPosition()) <= 5;
        ItemStack torche = sombre ? trouverTorcheReelle() : ItemStack.EMPTY;
        if (sombre && !torche.isEmpty() && !torcheSortie && getOffhandItem().isEmpty()) {
            setItemSlot(EquipmentSlot.OFFHAND, torche);
            setDropChance(EquipmentSlot.OFFHAND, 0.0F);
            torcheSortie = true;
        } else if ((!sombre || torche.isEmpty()) && torcheSortie) {
            setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
            torcheSortie = false;
        }
    }

    /** Regard anticipé le long du vrai chemin + relâchement naturel du sprint dans les virages. */
    private void regardNaturelEnMarchant() {
        if (ecritureChatActive || proie != null || terreAMiner > 0 || mode == Mode.SOCIAL) return;
        Path chemin = getNavigation().getPath();
        if (chemin == null || chemin.isDone()) return;

        // Si un joueur passe tout près devant elle, note ce qu'il fait et jette un bref coup d'œil
        long maintenant = System.currentTimeMillis();
        if (guideCible == null && maintenant >= prochainCoupOeil) {
            Player proche = level().getNearestPlayer(this, 8.0);
            if (proche != null && !proche.isSpectator() && hasLineOfSight(proche)) {
                if (proche.swinging) {
                    observationJoueur = "le joueur est en train de creuser/frapper juste à côté";
                    heureObservation = maintenant;
                } else if (distanceToSqr(proche) < 36.0) {
                    observationJoueur = "le joueur est tout près de toi";
                    heureObservation = maintenant;
                }
                getLookControl().setLookAt(proche.getEyePosition(), 22.0F, 20.0F);
                prochainCoupOeil = maintenant + 5_000L;
                return;
            }
        }

        // Regarde 2 nœuds en avant sur sa trajectoire réelle et coupe le sprint dans un virage serré
        int total = chemin.getNodeCount();
        if (total > 0) {
            int index = Math.min(chemin.getNextNodeIndex() + 2, total - 1);
            BlockPos noeud = chemin.getNodePos(index);
            double dx = (noeud.getX() + 0.5) - getX();
            double dz = (noeud.getZ() + 0.5) - getZ();
            float capNoeud = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
            if (isSprinting() && Math.abs(Mth.wrapDegrees(capNoeud - getYRot())) > 38.0F) {
                setSprinting(false);
            }
            getLookControl().setLookAt(noeud.getX() + 0.5, getEyeY() - 0.08, noeud.getZ() + 0.5, 24.0F, 20.0F);
        }
    }

    /** Le sneak est désactivé sauf en miroir direct quand le joueur s'accroupit juste devant elle. */
    private void vieSocialeDeJoueur() {
        if (ecritureChatActive || proie != null || terreAMiner > 0 || combatActif || guideCible != null) return;
        long maintenant = System.currentTimeMillis();

        if (gesteTicks <= 0 && maintenant >= prochainSalutJoueur) {
            Player toutProche = level().getNearestPlayer(this, 6.0);
            if (toutProche != null && toutProche.isShiftKeyDown() && hasLineOfSight(toutProche)) {
                arreterMouvement();
                getLookControl().setLookAt(toutProche.getEyePosition());
                faire(Geste.SALUER);
                prochainSalutJoueur = maintenant + 12_000L;
            }
        }

        if (gesteTicks <= 0 && snackTicks <= 0 && maintenant >= prochainSnack
                && (contient(sac, NpcEntity::bonneNourriture) || contient(cadeaux, NpcEntity::bonneNourriture))
                && random.nextDouble() < 0.12) {
            ItemStack encas = trouverNourritureVisuelle();
            if (!encas.isEmpty() && getOffhandItem().isEmpty()) {
                setItemSlot(EquipmentSlot.OFFHAND, encas);
                setDropChance(EquipmentSlot.OFFHAND, 0.0F);
                startUsingItem(InteractionHand.OFF_HAND);
                snackTicks = 28;
                prochainSnack = maintenant + 65_000L;
            }
        }
    }

    private ItemStack trouverNourritureVisuelle() {
        for (int i = 0; i < sac.getContainerSize(); i++) {
            ItemStack s = sac.getItem(i);
            if (!s.isEmpty() && bonneNourriture(s)) { ItemStack c = s.copy(); c.setCount(1); return c; }
        }
        for (int i = 0; i < cadeaux.getContainerSize(); i++) {
            ItemStack s = cadeaux.getItem(i);
            if (!s.isEmpty() && bonneNourriture(s)) { ItemStack c = s.copy(); c.setCount(1); return c; }
        }
        return ItemStack.EMPTY;
    }

    public void faire(Geste g) {
        if (ecritureChatActive) return;
        geste = g;
        gesteTicks = g == Geste.FRAPPER ? 1 : 14;
    }

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide() || !isAlive()) return;
        if (isInWater()) ticksDansEau++;
        else ticksDansEau = 0;

        // PRIORITÉ ABSOLUE : gel total tant que Cerveau affiche "est en train d'écrire..."
        if (enTrainDEcrire()) {
            appliquerGelEcriture();
            return;
        }
        if (snackTicks > 0 && --snackTicks == 0) {
            stopUsingItem();
            if (!combatActif && !torcheSortie) setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
        }
        if (tickCount % 5 == 0) ramasser();
        if (tickCount % 4 == 0) {
            gererPortillons();
            regardNaturelEnMarchant();
        }
        if (tickCount % 10 == 0) enregistrerSecteurActuel();
        if (tickCount % 40 == 0) scannerReperesReels();
        if (tickCount % 20 == 0) {
            gererTorche();
            antiBlocage();
            if (estFemme()) vieDeFemme();
            else if (estSukuna()) vieDeSukuna();
            vieSocialeDeJoueur();
            parlerSpontanement();
            positionsBloquees.entrySet().removeIf(e -> System.currentTimeMillis() >= e.getValue());
        }
        if (compteRendu != null && tickCount % 20 == 0) envoyerCompteRendu();
        if (gesteTicks > 0) {
            gesteTicks--;
            if (geste == Geste.SALUER) {
                setPose(gesteTicks > 4 ? Pose.CROUCHING : Pose.STANDING);
            } else if (geste == Geste.FRAPPER) {
                swing(InteractionHand.MAIN_HAND);
            }
            if (gesteTicks == 0) setPose(Pose.STANDING);
        }
    }

    @Override
    public boolean removeWhenFarAway(double distance) { return false; }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putString("Perso", perso);
        tag.putString("Apparence", getApparence());
        tag.put("Sac", sac.createTag(level().registryAccess()));
        tag.put("Cadeaux", cadeaux.createTag(level().registryAccess()));
        tag.putInt("Faveurs", faveurs);
        tag.putBoolean("Reste", reste);
        if (suit != null) tag.putUUID("Suit", suit);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.contains("Perso")) {
            perso = tag.getString("Perso");
            entityData.set(APPARENCE, tag.getString("Apparence"));
        }
        sac.fromTag(tag.getList("Sac", 10), level().registryAccess());
        reste = tag.getBoolean("Reste");
        suit = tag.hasUUID("Suit") ? tag.getUUID("Suit") : null;
        cadeaux.fromTag(tag.getList("Cadeaux", 10), level().registryAccess());
        faveurs = tag.getInt("Faveurs");
        doitAccueillir = false;
        arriveeFaite = true;
        if (estSukuna()) { suit = null; reste = false; }
    }

    // ---------- GOALS ----------

    private class EcrireChatGoal extends Goal {
        EcrireChatGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }
        @Override public boolean canUse() { return enTrainDEcrire(); }
        @Override public boolean canContinueToUse() { return enTrainDEcrire(); }
        @Override public void start() { appliquerGelEcriture(); }
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void tick() { appliquerGelEcriture(); }
    }

    /** Guide concrètement le joueur vers un vrai repère mémorisé (lac, arbre, fleur, base). */
    private class GuiderJoueurGoal extends Goal {
        private int recalcul;
        private int duree;

        GuiderJoueurGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }

        @Override public boolean canUse() { return guideCible != null && !ecritureChatActive; }
        @Override public boolean canContinueToUse() { return guideCible != null && !ecritureChatActive && duree < 600; }

        @Override
        public void start() {
            recalcul = 0;
            duree = 0;
            setSprinting(false);
        }

        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void tick() {
            duree++;
            Player j = guideJoueur == null ? null : level().getPlayerByUUID(guideJoueur);
            double distCible = distanceToSqr(Vec3.atCenterOf(guideCible));
            if (distCible <= 16.0) {
                arreterMouvement();
                getLookControl().setLookAt(guideCible.getX() + 0.5, guideCible.getY() + 0.5, guideCible.getZ() + 0.5);
                if (j != null) {
                    demandeur = j.getUUID();
                    terminer("tu viens d'arriver devant " + guideNom + " avec le joueur", "est arrivée devant " + guideNom + ".");
                }
                guideCible = null;
                return;
            }
            // Attend calmement si le joueur traîne trop loin derrière
            if (j != null && distanceToSqr(j) > 12 * 12) {
                arreterMouvement();
                getLookControl().setLookAt(j.getEyePosition());
                return;
            }
            if (--recalcul <= 0) {
                recalcul = 14;
                getNavigation().moveTo(guideCible.getX() + 0.5, guideCible.getY(), guideCible.getZ() + 0.5, 1.0);
            }
        }

        @Override
        public void stop() {
            if (duree >= 600) guideCible = null;
            arreterMouvement();
        }
    }

    /** Bref contact visuel à l'apparition (0 sneak, 0 saut), puis passe aussitôt à un vrai objectif. */
    private class ArriveeJoueurGoal extends Goal {
        private Player joueur;
        private int ticks;

        ArriveeJoueurGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }

        @Override
        public boolean canUse() {
            if (!doitAccueillir || arriveeFaite || ecritureChatActive) return false;
            joueur = level().getNearestPlayer(NpcEntity.this, 24);
            return joueur != null;
        }

        @Override
        public boolean canContinueToUse() {
            return !ecritureChatActive && joueur != null && joueur.isAlive() && ticks < 14;
        }

        @Override
        public void start() {
            ticks = 0;
            arreterMouvement();
            activiteActuelle = "repère son environnement";
        }

        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void tick() {
            ticks++;
            arreterMouvement();
            getLookControl().setLookAt(joueur.getEyePosition());
        }

        @Override
        public void stop() {
            arreterMouvement();
            doitAccueillir = false;
            arriveeFaite = true;
            joueur = null;
            changerMode(Mode.OBJECTIF);
            objectif = Objectif.AUCUN;
        }
    }

    private class SortirDeLeauGoal extends Goal {
        private BlockPos berge;
        private int duree;
        private int recalcul;

        SortirDeLeauGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }
        @Override public boolean canUse() { return isInWater() && proie == null && ticksDansEau >= 25; }
        @Override public boolean canContinueToUse() { return isInWater() && proie == null && duree < 160; }

        @Override
        public void start() {
            duree = 0; recalcul = 0;
            berge = trouverBergeAtteignable();
            activiteActuelle = "sort de l'eau";
        }

        private BlockPos trouverBergeAtteignable() {
            BlockPos moi = blockPosition();
            BlockPos meilleure = null;
            double meilleureDist = Double.MAX_VALUE;
            for (int r = 2; r <= 16; r += 2) {
                for (int dx = -r; dx <= r; dx += 2) {
                    for (int dz = -r; dz <= r; dz += 2) {
                        if (Math.abs(dx) < r && Math.abs(dz) < r) continue;
                        for (int dy = -1; dy <= 2; dy++) {
                            BlockPos p = moi.offset(dx, dy, dz);
                            if (estTerreFerme(p)) {
                                double d = p.distSqr(moi);
                                if (d < meilleureDist) {
                                    Path c = getNavigation().createPath(p, 0);
                                    if (c != null && c.canReach()) { meilleure = p.immutable(); meilleureDist = d; }
                                }
                            }
                        }
                    }
                }
                if (meilleure != null) return meilleure;
            }
            return null;
        }

        private BlockPos trouverRebordSecProche() {
            BlockPos moi = blockPosition();
            BlockPos meilleur = null;
            double meilleureDist = Double.MAX_VALUE;
            for (BlockPos p : BlockPos.betweenClosed(moi.offset(-5, -1, -5), moi.offset(5, 3, 5))) {
                if (estTerreFerme(p)) {
                    double d = p.distSqr(moi);
                    if (d < meilleureDist) { meilleur = p.immutable(); meilleureDist = d; }
                }
            }
            return meilleur;
        }

        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void tick() {
            duree++; setSprinting(false);
            if (berge != null) {
                if (--recalcul <= 0) {
                    recalcul = 14;
                    getNavigation().moveTo(berge.getX() + 0.5, berge.getY(), berge.getZ() + 0.5, 1.0);
                }
            } else if (--recalcul <= 0) {
                recalcul = 16;
                berge = trouverBergeAtteignable();
            }
            if (duree >= 80 && isInWater()) {
                BlockPos rebord = berge != null && berge.distSqr(blockPosition()) <= 36 ? berge : trouverRebordSecProche();
                if (rebord != null) {
                    teleportTo(rebord.getX() + 0.5, rebord.getY(), rebord.getZ() + 0.5);
                    arreterMouvement(); ticksDansEau = 0; duree = 160;
                }
            }
        }

        @Override public void stop() { berge = null; arreterMouvement(); }
    }

    /** Mode SOCIAL : attend calmement la réponse du joueur (0 sneak gratuit, 0 saut gratuit). */
    private class SocialAttenteGoal extends Goal {
        private Player joueur;

        SocialAttenteGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }

        @Override
        public boolean canUse() {
            if (!enAttenteReponse || ecritureChatActive || reste || suit != null
                    || guideCible != null || proie != null || terreAMiner > 0) return false;
            joueur = level().getNearestPlayer(NpcEntity.this, 24);
            if (joueur == null || !joueur.isAlive()) { enAttenteReponse = false; return false; }
            return true;
        }

        @Override
        public boolean canContinueToUse() {
            if (!enAttenteReponse || ecritureChatActive || reste || suit != null
                    || guideCible != null || proie != null || terreAMiner > 0) return false;
            if (System.currentTimeMillis() - debutAttenteReponse > 10_000L) {
                enAttenteReponse = false;
                changerMode(Mode.ENNUI);
                return false;
            }
            return joueur != null && joueur.isAlive();
        }

        @Override
        public void start() {
            arreterMouvement();
            setPose(Pose.STANDING);
            activiteActuelle = "attend la réponse du joueur";
        }

        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void tick() {
            arreterMouvement();
            setPose(Pose.STANDING);
            getLookControl().setLookAt(joueur.getEyePosition());
        }

        @Override public void stop() { setPose(Pose.STANDING); arreterMouvement(); }
    }

    /** Mode OBJECTIF : bois -> craft planches, exploration réelle par secteurs inédits, fleurs -> cadeau. */
    private class ObjectifGoal extends Goal {
        private BlockPos blocCible;
        private Vec3 destExplore;
        private ServerPlayer destinataire;
        private int buchesRestantes;
        private int coups;
        private int tempsCasse = 22;
        private int duree;
        private int pauseCourte;
        private int recalcul;

        ObjectifGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }

        @Override
        public boolean canUse() {
            if (mode != Mode.OBJECTIF || ecritureChatActive || enAttenteReponse || reste || suit != null
                    || guideCible != null || proie != null || terreAMiner > 0 || --pauseCourte > 0) return false;
            return choisirObjectif();
        }

        private boolean choisirObjectif() {
            blocCible = null; destExplore = null; destinataire = null;
            coups = 0; duree = 0; recalcul = 0;
            Player j = level().getNearestPlayer(NpcEntity.this, 48);
            long maintenant = System.currentTimeMillis();

            // 1. Conscience naturelle du joueur proche qui agit (sans coller ni suivre en laisse)
            if (j instanceof ServerPlayer sp && !sp.isSpectator() && sp.swinging
                    && distanceToSqr(sp) <= 10 * 10 && maintenant >= prochaineObservation) {
                prochaineObservation = maintenant + 24_000L;
                observationJoueur = "le joueur travaillait/minait près de toi";
                heureObservation = maintenant;
                destinataire = sp;
                objectif = Objectif.OBSERVER_JOUEUR;
                intention = "regarde brièvement ce que fait le joueur";
                activiteActuelle = "jette un œil à ce que fait le joueur";
                arreterMouvement();
                return true;
            }

            // 2. Plan en cours : Femme apporte une vraie fleur ou nourriture si elle en a déjà récolté
            if (estFemme() && j instanceof ServerPlayer sp && !sp.isSpectator()) {
                boolean faim = sp.getFoodData().getFoodLevel() <= 14 && !sp.isCreative();
                if (faim && maintenant >= prochainRepas
                        && (contient(cadeaux, NpcEntity::bonneNourriture) || contient(sac, NpcEntity::bonneNourriture))) {
                    planActuel = PlanHumain.OFFRIR_AU_JOUEUR;
                    objectif = Objectif.OFFRIR_CADEAU; destinataire = sp;
                    intention = "t'apporter de la nourriture parce que tu as faim";
                    activiteActuelle = "apporte à manger au joueur";
                    return true;
                }
                if (maintenant >= prochaineFleur && compterFleurs(cadeaux) > 0) {
                    planActuel = PlanHumain.OFFRIR_AU_JOUEUR;
                    objectif = Objectif.OFFRIR_CADEAU; destinataire = sp;
                    intention = "t'offrir une fleur cueillie pour toi";
                    activiteActuelle = "apporte une fleur au joueur";
                    return true;
                }
            }

            // 3. Suite logique du plan BOIS_ET_PLANCHES : si elle a déjà du bois et un établi proche, craft !
            if (compterItemTag(sac, ItemTags.LOGS) >= 1) {
                BlockPos etabli = chercherBloc(Blocks.CRAFTING_TABLE, 18);
                if (etabli != null && allerVers(etabli.getX() + 0.5, etabli.getY(), etabli.getZ() + 0.5, 1.0, 1)) {
                    planActuel = PlanHumain.BOIS_ET_PLANCHES;
                    objectif = Objectif.CRAFT_PLANCHES; blocCible = etabli;
                    intention = "transformer les bûches récoltées en planches";
                    activiteActuelle = "va crafter des planches à l'établi";
                    return true;
                }
            }

            // 4. Poursuit le plan en cours au lieu de tirer aux dés toutes les 2 secondes
            if (planActuel == PlanHumain.BOIS_ET_PLANCHES && compterItemTag(sac, ItemTags.LOGS) < 8) {
                BlockPos arbre = chercherArbreNaturel(24);
                if (arbre != null && allerVers(arbre.getX() + 0.5, arbre.getY(), arbre.getZ() + 0.5, 1.0, 1)) {
                    dernierArbreVu = arbre;
                    objectif = Objectif.COUPER_BOIS; blocCible = arbre;
                    buchesRestantes = 3 + random.nextInt(3);
                    intention = "récolter tout le tronc pour avoir assez de bois";
                    activiteActuelle = "va couper du bois sur un arbre";
                    return true;
                }
            }

            // 5. Choix humain motivé par le contexte réel (besoins du sac / curiosité / personnalité)
            int buches = compterItemTag(sac, ItemTags.LOGS);
            if (buches < 4) {
                BlockPos arbre = chercherArbreNaturel(24);
                if (arbre != null && allerVers(arbre.getX() + 0.5, arbre.getY(), arbre.getZ() + 0.5, 1.0, 1)) {
                    dernierArbreVu = arbre;
                    planActuel = PlanHumain.BOIS_ET_PLANCHES;
                    objectif = Objectif.COUPER_BOIS; blocCible = arbre;
                    buchesRestantes = 3 + random.nextInt(3);
                    intention = "faire un stock de bois utile pour la suite";
                    activiteActuelle = "va couper du bois sur un arbre";
                    return true;
                }
            }

            if (estFemme() && compterFleurs(cadeaux) < 3) {
                BlockPos fleur = chercherFleurAccessible(18);
                if (fleur != null && allerVers(fleur.getX() + 0.5, fleur.getY(), fleur.getZ() + 0.5, 1.0, 0)) {
                    derniereFleurVue = fleur;
                    planActuel = PlanHumain.CUEILLIR_FLEUR;
                    objectif = Objectif.CUEILLIR_FLEURS; blocCible = fleur;
                    intention = "cueillir une belle fleur pour te faire plaisir";
                    activiteActuelle = "va cueillir une fleur";
                    return true;
                }
            }

            // 6. Vraie exploration vers un secteur 16x16 inédit avec pause d'observation à l'arrivée
            Vec3 dest = choisirCapInedit();
            if (dest != null && allerVers(dest.x, dest.y, dest.z, 1.0, 0)) {
                planActuel = PlanHumain.EXPLORER_HORIZON;
                objectif = Objectif.EXPLORER; destExplore = dest;
                intention = "découvrir un endroit pas encore visité et repérer des ressources";
                activiteActuelle = "explore une nouvelle zone";
                return true;
            }

            // 7. Brève pause humaine (comme ouvrir l'inventaire ou réfléchir)
            planActuel = PlanHumain.AUCUN;
            objectif = Objectif.INVENTAIRE_PAUSE;
            intention = "vérifie son sac et réfléchit à la suite";
            activiteActuelle = "fait une pause rapide";
            arreterMouvement();
            return true;
        }

        private Vec3 choisirCapInedit() {
            BlockPos moi = blockPosition();
            for (int essai = 0; essai < 10; essai++) {
                float angleDeg = capExploration + (essai == 0 ? 0.0F : (random.nextFloat() - 0.5F) * 90.0F);
                float rad = angleDeg * Mth.DEG_TO_RAD;
                int dist = 20 + random.nextInt(14);
                int tx = moi.getX() + (int) Math.round(-Mth.sin(rad) * dist);
                int tz = moi.getZ() + (int) Math.round(Mth.cos(rad) * dist);
                if (secteursVisites.contains(cleSecteur(tx, tz)) && essai < 7) continue;
                for (int dy = 4; dy >= -4; dy--) {
                    BlockPos p = new BlockPos(tx, moi.getY() + dy, tz);
                    if (estTerreFerme(p) && !estPositionBloquee(p)) {
                        Path c = getNavigation().createPath(p, 0);
                        if (c != null && c.canReach()) {
                            capExploration = angleDeg + (random.nextFloat() - 0.5F) * 28.0F;
                            return Vec3.atCenterOf(p);
                        }
                    }
                }
            }
            capExploration = (capExploration + 75.0F + random.nextFloat() * 40.0F) % 360.0F;
            Vec3 secours = LandRandomPos.getPos(NpcEntity.this, 18, 5);
            return (secours != null && estTerreFerme(BlockPos.containing(secours))) ? secours : null;
        }

        @Override
        public boolean canContinueToUse() {
            if (mode != Mode.OBJECTIF || ecritureChatActive || enAttenteReponse || reste || suit != null
                    || guideCible != null || proie != null || terreAMiner > 0) return false;
            return objectif != Objectif.AUCUN && duree < 320;
        }

        @Override public void start() { duree = 0; coups = 0; recalcul = 0; setSprinting(false); }
        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void tick() {
            duree++;
            switch (objectif) {
                case COUPER_BOIS -> tickCouperBois();
                case CRAFT_PLANCHES -> tickCraftPlanches();
                case EXPLORER -> tickExplorer();
                case CUEILLIR_FLEURS -> tickCueillirFleur();
                case OFFRIR_CADEAU -> tickOffrirCadeau();
                case OBSERVER_JOUEUR -> tickObserverJoueur();
                case INVENTAIRE_PAUSE -> tickInventairePause();
                default -> objectif = Objectif.AUCUN;
            }
        }

        private void tickObserverJoueur() {
            arreterMouvement();
            if (destinataire == null || !destinataire.isAlive() || duree >= 42) {
                objectif = Objectif.AUCUN;
                return;
            }
            getLookControl().setLookAt(destinataire.getEyePosition(), 20.0F, 18.0F);
        }

        private void tickInventairePause() {
            arreterMouvement();
            if (duree >= 26) {
                objectif = Objectif.AUCUN;
            }
        }

        private void tickCouperBois() {
            if (blocCible == null || !level().getBlockState(blocCible).is(BlockTags.LOGS)) {
                if (buchesRestantes > 0 && blocCible != null && level().getBlockState(blocCible.above()).is(BlockTags.LOGS)) {
                    blocCible = blocCible.above(); coups = 0;
                } else { objectif = Objectif.AUCUN; return; }
            }
            double distSqr = distanceToSqr(Vec3.atCenterOf(blocCible));
            // Ne fixe PAS l'arbre de loin : regarde le chemin jusqu'à être proche !
            if (distSqr > 15.0) {
                if (--recalcul <= 0) {
                    recalcul = 14;
                    double vit = distSqr < 25.0 ? 0.85 : 1.0;
                    if (!allerVers(blocCible.getX() + 0.5, blocCible.getY(), blocCible.getZ() + 0.5, vit, 1)) {
                        bloquerPositionCourante(25_000L);
                        objectif = Objectif.AUCUN;
                    }
                }
                return;
            }
            arreterMouvement();
            BlockState etat = level().getBlockState(blocCible);
            getLookControl().setLookAt(blocCible.getX() + 0.5, blocCible.getY() + 0.5, blocCible.getZ() + 0.5);
            ItemStack outil = choisirOutilReelPour(etat);
            setItemSlot(EquipmentSlot.MAINHAND, outil);
            setDropChance(EquipmentSlot.MAINHAND, 0.0F);
            tempsCasse = outil.isEmpty() ? 26 : 14;
            coups++;
            if (coups % 5 == 1) {
                swing(InteractionHand.MAIN_HAND);
                SoundType son = etat.getSoundType();
                level().playSound(null, blocCible, son.getHitSound(), SoundSource.BLOCKS, 0.45F, 0.9F + random.nextFloat() * 0.2F);
                if (level() instanceof ServerLevel monde) {
                    monde.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, etat),
                            blocCible.getX() + 0.5, blocCible.getY() + 0.5, blocCible.getZ() + 0.5,
                            4, 0.22, 0.22, 0.22, 0.04);
                }
            }
            level().destroyBlockProgress(getId(), blocCible, Math.min(9, coups * 10 / tempsCasse));
            if (coups < tempsCasse) return;
            ServerLevel monde = (ServerLevel) level();
            monde.levelEvent(2001, blocCible, Block.getId(etat));
            sac.addItem(new ItemStack(etat.getBlock()));
            monde.destroyBlock(blocCible, false);
            level().destroyBlockProgress(getId(), blocCible, -1);
            coups = 0; buchesRestantes--;
            noter("tu viens de couper du bois (" + compterItemTag(sac, ItemTags.LOGS) + " bûches dans ton sac)");
            if (buchesRestantes <= 0) {
                setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
                objectif = Objectif.AUCUN;
            }
        }

        private void tickCraftPlanches() {
            if (blocCible == null || !level().getBlockState(blocCible).is(Blocks.CRAFTING_TABLE)) {
                objectif = Objectif.AUCUN; return;
            }
            double distSqr = distanceToSqr(Vec3.atCenterOf(blocCible));
            if (distSqr > 10.0) {
                if (--recalcul <= 0) {
                    recalcul = 14;
                    double vit = distSqr < 22.0 ? 0.84 : 1.0;
                    if (!allerVers(blocCible.getX() + 0.5, blocCible.getY(), blocCible.getZ() + 0.5, vit, 1)) {
                        bloquerPositionCourante(25_000L);
                        objectif = Objectif.AUCUN;
                    }
                }
                return;
            }
            arreterMouvement();
            getLookControl().setLookAt(blocCible.getX() + 0.5, blocCible.getY() + 0.6, blocCible.getZ() + 0.5);
            if (++coups == 16) {
                ItemStack buche = prendre(sac, s -> s.is(ItemTags.LOGS), 1);
                if (!buche.isEmpty()) {
                    sac.addItem(planchesPourBuche(buche));
                    swing(InteractionHand.MAIN_HAND);
                    level().playSound(null, blocCible, SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 0.7F, 1.0F);
                    noter("tu viens de crafter 4 planches à l'établi");
                }
                objectif = Objectif.AUCUN;
            }
        }

        private void tickExplorer() {
            if (destExplore == null) { objectif = Objectif.AUCUN; return; }
            enregistrerSecteurActuel();
            double d = distanceToSqr(destExplore);
            boolean virageDoux = d > 16 * 16;
            setSprinting(virageDoux);
            if (d < 9.0) {
                arreterMouvement();
                setSprinting(false);
                scannerReperesReels();
                // Arrivée naturelle : observe brièvement le repère réellement trouvé au lieu de repartir en 0 tick
                if (dernierLacVu != null && dernierLacVu.distSqr(blockPosition()) < 26 * 26) {
                    getLookControl().setLookAt(dernierLacVu.getX() + 0.5, dernierLacVu.getY() + 0.5, dernierLacVu.getZ() + 0.5, 18.0F, 16.0F);
                }
                planActuel = PlanHumain.AUCUN;
                objectif = Objectif.INVENTAIRE_PAUSE;
                duree = 0;
                activiteActuelle = "observe la zone découverte";
            } else if (getNavigation().isDone()) {
                scannerReperesReels();
                planActuel = PlanHumain.AUCUN;
                objectif = Objectif.AUCUN;
            }
        }

        private void tickCueillirFleur() {
            if (blocCible == null || !level().getBlockState(blocCible).is(BlockTags.SMALL_FLOWERS)) {
                objectif = Objectif.AUCUN; return;
            }
            double distSqr = distanceToSqr(Vec3.atCenterOf(blocCible));
            // Ne fixe PAS la fleur depuis loin : suit son chemin jusqu'à être tout près !
            if (distSqr > 5.8) {
                if (getNavigation().isDone()) {
                    if (--recalcul <= 0) {
                        recalcul = 18;
                        if (duree > 90 || !allerVers(blocCible.getX() + 0.5, blocCible.getY(), blocCible.getZ() + 0.5, 0.9, 0)) {
                            bloquerPositionCourante(25_000L);
                            objectif = Objectif.AUCUN;
                        }
                    }
                }
                return;
            }
            arreterMouvement();
            getLookControl().setLookAt(blocCible.getX() + 0.5, blocCible.getY() + 0.3, blocCible.getZ() + 0.5);
            BlockState etat = level().getBlockState(blocCible);
            cadeaux.addItem(new ItemStack(etat.getBlock()));
            swing(InteractionHand.MAIN_HAND);
            level().levelEvent(2001, blocCible, Block.getId(etat));
            level().destroyBlock(blocCible, false);
            objectif = Objectif.AUCUN;
        }

        private void tickOffrirCadeau() {
            if (destinataire == null || !destinataire.isAlive()) { objectif = Objectif.AUCUN; return; }
            double d = distanceToSqr(destinataire);
            if (d <= 10.5) {
                arreterMouvement();
                getLookControl().setLookAt(destinataire.getEyePosition());
                long maintenant = System.currentTimeMillis();
                boolean faim = destinataire.getFoodData().getFoodLevel() <= 14 && !destinataire.isCreative();
                if (faim && maintenant >= prochainRepas) {
                    ItemStack repas = prendre(cadeaux, NpcEntity::bonneNourriture, 3);
                    if (repas.isEmpty()) repas = prendre(sac, NpcEntity::bonneNourriture, 3);
                    if (!repas.isEmpty()) {
                        offrir(destinataire, repas);
                        prochainRepas = maintenant + 35_000L;
                        objectif = Objectif.AUCUN;
                        return;
                    }
                }
                ItemStack fleur = prendre(cadeaux, s -> !bonneNourriture(s), 1);
                if (!fleur.isEmpty()) {
                    offrir(destinataire, fleur);
                    prochaineFleur = maintenant + 30_000L + random.nextInt(15_000);
                }
                objectif = Objectif.AUCUN;
            } else if (--recalcul <= 0) {
                recalcul = 12;
                setSprinting(d > 14 * 14);
                getNavigation().moveTo(destinataire, d > 14 * 14 ? 1.05 : 1.0);
            }
        }

        @Override
        public void stop() {
            if (blocCible != null) level().destroyBlockProgress(getId(), blocCible, -1);
            setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            setPose(Pose.STANDING);
            arreterMouvement();
            blocCible = null; destExplore = null; destinataire = null;
            objectif = Objectif.AUCUN;
            pauseCourte = 8 + random.nextInt(10);
        }
    }

    /** Mode ENNUI : bricoles réelles (feuilles, herbe, promenade courte) — 0 saut ni sneak gratuit. */
    private class EnnuiGoal extends Goal {
        private EnnuiTache tache = EnnuiTache.RIEN;
        private BlockPos bloc;
        private Vec3 cible;
        private int duree;
        private int pause;

        EnnuiGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }

        @Override
        public boolean canUse() {
            if (mode != Mode.ENNUI || ecritureChatActive || enAttenteReponse || reste || suit != null
                    || guideCible != null || proie != null || terreAMiner > 0 || --pause > 0) return false;
            if (System.currentTimeMillis() - debutMode > 12_000L) {
                changerMode(Mode.OBJECTIF);
                return false;
            }
            return choisirBricole();
        }

        private boolean choisirBricole() {
            bloc = null; cible = null;
            double r = random.nextDouble();
            BlockPos moi = blockPosition();
            if (r < 0.35) {
                for (BlockPos p : BlockPos.betweenClosed(moi.offset(-8, 0, -8), moi.offset(8, 2, 8))) {
                    if (level().getBlockState(p).is(BlockTags.LEAVES) && !estPositionBloquee(p)) {
                        Path c = getNavigation().createPath(p, 1);
                        if (c != null && c.canReach()) {
                            bloc = p.immutable(); tache = EnnuiTache.CASSER_FEUILLES;
                            activiteActuelle = "casse quelques feuilles en attendant";
                            return getNavigation().moveTo(c, 1.0);
                        }
                    }
                }
            }
            if (r < 0.70) {
                for (BlockPos p : BlockPos.betweenClosed(moi.offset(-8, -1, -8), moi.offset(8, 1, 8))) {
                    if (level().getBlockState(p).is(Blocks.SHORT_GRASS) && !estPositionBloquee(p)) {
                        Path c = getNavigation().createPath(p, 0);
                        if (c != null && c.canReach()) {
                            bloc = p.immutable(); tache = EnnuiTache.RAMASSER_HERBE;
                            activiteActuelle = "ramasse un peu d'herbe en attendant";
                            return getNavigation().moveTo(c, 1.0);
                        }
                    }
                }
            }
            Vec3 dest = LandRandomPos.getPos(NpcEntity.this, 10, 4);
            if (dest != null && estTerreFerme(BlockPos.containing(dest))) {
                cible = dest; tache = EnnuiTache.MARCHER_CALME;
                activiteActuelle = "marche tranquillement dans les alentours";
                return allerVers(dest.x, dest.y, dest.z, 1.0);
            }
            changerMode(Mode.OBJECTIF);
            return false;
        }

        @Override
        public boolean canContinueToUse() {
            return mode == Mode.ENNUI && !ecritureChatActive && !enAttenteReponse && !reste && suit == null
                    && guideCible == null && proie == null && terreAMiner == 0 && tache != EnnuiTache.RIEN && duree < 140;
        }

        @Override public void start() { duree = 0; setSprinting(false); }
        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void tick() {
            duree++;
            if ((tache == EnnuiTache.CASSER_FEUILLES || tache == EnnuiTache.RAMASSER_HERBE) && bloc != null) {
                double d = distanceToSqr(Vec3.atCenterOf(bloc));
                if (d >= 7.5) {
                    if (getNavigation().isDone()) {
                        arreterMouvement();
                        tache = EnnuiTache.RIEN;
                    }
                    return;
                }
                arreterMouvement();
                getLookControl().setLookAt(bloc.getX() + 0.5, bloc.getY() + 0.5, bloc.getZ() + 0.5);
                BlockState etat = level().getBlockState(bloc);
                if (etat.is(BlockTags.LEAVES) || etat.is(Blocks.SHORT_GRASS)) {
                    swing(InteractionHand.MAIN_HAND);
                    level().levelEvent(2001, bloc, Block.getId(etat));
                    if (level() instanceof ServerLevel monde) {
                        for (ItemStack drop : Block.getDrops(etat, monde, bloc, null)) sac.addItem(drop);
                    }
                    level().destroyBlock(bloc, false);
                }
                tache = EnnuiTache.RIEN;
            } else if (cible != null && (distanceToSqr(cible) < 4.5 || getNavigation().isDone())) {
                arreterMouvement();
                tache = EnnuiTache.RIEN;
            }
        }

        @Override
        public void stop() {
            bloc = null; cible = null; tache = EnnuiTache.RIEN;
            arreterMouvement(); pause = 8 + random.nextInt(12);
        }
    }

    private class FuirCreeperGoal extends Goal {
        private Creeper danger;
        private int recalcul;
        FuirCreeperGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }
        @Override public boolean canUse() {
            danger = level().getEntitiesOfClass(Creeper.class, getBoundingBox().inflate(7.5),
                    c -> c.isAlive() && c.getSwellDir() > 0)
                    .stream().min(Comparator.comparingDouble(NpcEntity.this::distanceToSqr)).orElse(null);
            return danger != null;
        }
        @Override public boolean canContinueToUse() { return danger != null && danger.isAlive() && distanceToSqr(danger) < 9 * 9; }
        @Override public void start() {
            recalcul = 0; ecritureChatActive = false; entityData.set(EN_ECRITURE, false);
            activiteActuelle = "fuit un creeper qui va exploser";
            setPose(Pose.STANDING); setSprinting(true);
        }
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void tick() {
            getLookControl().setLookAt(danger.getEyePosition());
            if (--recalcul <= 0) {
                recalcul = 8;
                Vec3 fuite = DefaultRandomPos.getPosAway(NpcEntity.this, 11, 4, danger.position());
                if (fuite != null) getNavigation().moveTo(fuite.x, fuite.y, fuite.z, 1.08);
            }
            setSprinting(true);
        }
        @Override public void stop() { danger = null; arreterMouvement(); }
    }

    private class SuivreGoal extends Goal {
        private Player cible;
        private int recalcul;
        private final double angleEcart;
        SuivreGoal() {
            setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
            int h = Math.abs(getUUID().hashCode());
            this.angleEcart = ((h % 3) - 1) * 0.72;
        }
        @Override public boolean canUse() {
            if (ecritureChatActive) return false;
            cible = suit == null ? null : level().getPlayerByUUID(suit);
            return cible != null && distanceToSqr(cible) > 20;
        }
        @Override public boolean canContinueToUse() {
            return !ecritureChatActive && cible != null && suit != null && cible.isAlive() && distanceToSqr(cible) > 12;
        }
        @Override public void start() { recalcul = 0; }
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void tick() {
            getLookControl().setLookAt(cible.getEyePosition());
            double distSqr = distanceToSqr(cible);
            if (distSqr > 48 * 48 && cible.onGround()) {
                teleportTo(cible.getX(), cible.getY(), cible.getZ());
                arreterMouvement(); return;
            }
            boolean joueurSneak = cible.isShiftKeyDown() && distSqr < 9 * 9;
            if (gesteTicks <= 0) setPose(joueurSneak ? Pose.CROUCHING : Pose.STANDING);
            boolean doitSprinter = !joueurSneak && (distSqr > 100 || cible.isSprinting());
            setSprinting(doitSprinter);
            if (--recalcul <= 0) {
                recalcul = doitSprinter ? 8 : 12;
                float rad = cible.getYRot() * Mth.DEG_TO_RAD + (float) angleEcart;
                double ox = cible.getX() + Mth.sin(rad) * 3.4;
                double oz = cible.getZ() - Mth.cos(rad) * 3.4;
                getNavigation().moveTo(ox, cible.getY(), oz, joueurSneak ? 0.45 : doitSprinter ? 1.05 : 1.0);
            }
        }
        @Override public void stop() {
            arreterMouvement();
            if (gesteTicks <= 0) setPose(Pose.STANDING);
        }
    }

    private class AttaquerGoal extends Goal {
        private int recharge; private int duree; private Mob visee;
        private float coteStrafe = 0.48F; private int changeStrafe = 22;
        private int bouclierTicks; private boolean aBouclier;
        AttaquerGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }
        @Override public boolean canUse() { return proie != null; }
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void start() {
            combatActif = true; ecritureChatActive = false; entityData.set(EN_ECRITURE, false); torcheSortie = false;
            ItemStack arme = choisirMeilleureArmeReelle();
            ItemStack bouclier = trouverBouclierReel();
            aBouclier = !bouclier.isEmpty();
            setItemSlot(EquipmentSlot.MAINHAND, arme); setDropChance(EquipmentSlot.MAINHAND, 0.0F);
            setItemSlot(EquipmentSlot.OFFHAND, bouclier); setDropChance(EquipmentSlot.OFFHAND, 0.0F);
            visee = null; bouclierTicks = 0;
        }
        @Override public void tick() {
            if (proie == null) return;
            if (proie != visee) {
                visee = proie; duree = 0; recharge = 0;
                coteStrafe = random.nextBoolean() ? 0.48F : -0.48F;
                changeStrafe = 22 + random.nextInt(14);
            }
            String nom = proie.getName().getString();
            if (!proie.isAlive()) {
                Mob mort = proie; proie = null;
                if (chasse) { chasse = false; apresChasse(mort); }
                else terminer("tu viens de tuer " + nom, "vient de tuer " + nom + ".");
                return;
            }
            if (++duree > 25 * 20 || distanceToSqr(proie) > 36 * 36) {
                proie = null;
                if (!chasse) terminer("tu n'as pas réussi à tuer " + nom, "n'a pas réussi à tuer " + nom + ".");
                chasse = false; return;
            }
            getLookControl().setLookAt(proie.getEyePosition());
            double distSqr = distanceToSqr(proie);
            if (--changeStrafe <= 0) { coteStrafe = -coteStrafe; changeStrafe = 22 + random.nextInt(16); }
            if (bouclierTicks > 0 && --bouclierTicks == 0) stopUsingItem();
            else if (aBouclier && estTireur(proie) && distSqr > 20 && distSqr < 196 && recharge > 3 && random.nextInt(16) == 0) {
                startUsingItem(InteractionHand.OFF_HAND); bouclierTicks = 12;
            }
            if (distSqr > 18) {
                setSprinting(distSqr > 64);
                if (duree % 7 == 1) getNavigation().moveTo(proie, distSqr > 64 ? 1.05 : 1.0);
            } else {
                getNavigation().stop(); setSprinting(false);
                float avancer = distSqr < 4.5 ? -0.25F : distSqr > 10.5 ? 0.55F : 0.0F;
                getMoveControl().strafe(avancer, coteStrafe);
                if (onGround() && recharge <= 4 && recharge >= 1 && distSqr <= 12.0 && bouclierTicks == 0 && random.nextDouble() < 0.45) {
                    getJumpControl().jump();
                }
            }
            if (--recharge <= 0 && distSqr < 9.0) {
                if (bouclierTicks > 0) { stopUsingItem(); bouclierTicks = 0; }
                frapperCommeJoueur(proie, isSprinting() && distSqr > 5.0);
                recharge = getMainHandItem().isEmpty() ? 10 + random.nextInt(4) : 12 + random.nextInt(4);
                if (aBouclier && random.nextDouble() < 0.3 && (proie instanceof Enemy)) {
                    startUsingItem(InteractionHand.OFF_HAND); bouclierTicks = 7;
                }
            }
        }
        @Override public void stop() {
            stopUsingItem();
            setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
            combatActif = false; arreterMouvement();
        }
    }

    private class MinerGoal extends Goal {
        private BlockPos bloc; private int duree; private int coups;
        private int tempsTotal = 16; private final Set<BlockPos> rates = new HashSet<>();
        MinerGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }
        @Override public boolean canUse() { return terreAMiner > 0; }
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void start() { bloc = null; rates.clear(); }
        private boolean bonBloc(BlockPos p) {
            BlockState dessus = level().getBlockState(p.above());
            Player j = demandeur == null ? null : level().getPlayerByUUID(demandeur);
            return p.getY() >= hauteurDepart - 1 && !rates.contains(p)
                    && level().getBlockState(p).is(BlockTags.DIRT)
                    && dessus.getFluidState().isEmpty() && dessus.getCollisionShape(level(), p.above()).isEmpty()
                    && !p.equals(blockPosition().below())
                    && (j == null || !p.equals(j.blockPosition().below()));
        }
        private BlockPos chercher() {
            BlockPos moi = blockPosition(); BlockPos meilleur = null;
            for (BlockPos p : BlockPos.betweenClosed(moi.offset(-8, -2, -8), moi.offset(8, 2, 8))) {
                if (bonBloc(p) && (meilleur == null || p.distSqr(moi) < meilleur.distSqr(moi))) meilleur = p.immutable();
            }
            return meilleur;
        }
        @Override public void tick() {
            if (terreAMiner <= 0) return;
            Player j = demandeur == null ? null : level().getPlayerByUUID(demandeur);
            if (j == null || distanceToSqr(j) > 28 * 28) { terreAMiner = 0; return; }
            if (bloc == null || !bonBloc(bloc)) {
                oublierBloc(); bloc = chercher(); duree = 0;
                if (bloc == null) {
                    int pris = TERRE_VOULUE - terreAMiner; terreAMiner = 0;
                    terminer("tu n'as plus trouvé de terre ici, tu as miné " + pris + " blocs",
                            "ne trouve plus de terre ici (" + pris + " blocs minés).");
                    return;
                }
                ItemStack outil = choisirOutilReelPour(level().getBlockState(bloc));
                setItemSlot(EquipmentSlot.MAINHAND, outil); setDropChance(EquipmentSlot.MAINHAND, 0.0F);
                tempsTotal = outil.isEmpty() ? 16 + random.nextInt(4) : 10 + random.nextInt(3);
            }
            double distSqr = distanceToSqr(Vec3.atCenterOf(bloc));
            if (distSqr > 10.5) {
                setPose(Pose.STANDING); setSprinting(false);
                if (duree++ % 10 == 0) getNavigation().moveTo(bloc.getX() + 0.5, bloc.getY() + 1, bloc.getZ() + 0.5, 1.0);
                if (duree > 110) { rates.add(bloc); oublierBloc(); }
                return;
            }
            arreterMouvement();
            BlockState etat = level().getBlockState(bloc);
            getLookControl().setLookAt(bloc.getX() + 0.5, bloc.getY() + 0.5, bloc.getZ() + 0.5);
            coups++;
            if (coups % 4 == 1) {
                swing(InteractionHand.MAIN_HAND);
                SoundType son = etat.getSoundType();
                level().playSound(null, bloc, son.getHitSound(), SoundSource.BLOCKS, 0.45F, 0.9F + random.nextFloat() * 0.2F);
                if (level() instanceof ServerLevel monde) {
                    monde.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, etat),
                            bloc.getX() + 0.5, bloc.getY() + 0.85, bloc.getZ() + 0.5, 4, 0.22, 0.12, 0.22, 0.04);
                }
            }
            level().destroyBlockProgress(getId(), bloc, Math.min(9, coups * 10 / tempsTotal));
            if (coups < tempsTotal) return;
            ServerLevel monde = (ServerLevel) level();
            monde.levelEvent(2001, bloc, Block.getId(etat));
            zonesButin.put(bloc.immutable(), System.currentTimeMillis() + 8_000L);
            for (ItemStack butin : Block.getDrops(etat, monde, bloc, null)) Block.popResource(monde, bloc, butin);
            monde.destroyBlock(bloc, false);
            oublierBloc();
            if (--terreAMiner == 0) {
                terminer("tu viens de finir de miner " + TERRE_VOULUE + " blocs de terre, ils sont autour de toi ou dans ton sac",
                        "a fini de miner " + TERRE_VOULUE + " blocs de terre.");
            }
        }
        private void oublierBloc() {
            if (bloc != null) level().destroyBlockProgress(getId(), bloc, -1);
            bloc = null; coups = 0; duree = 0;
        }
        @Override public void stop() {
            oublierBloc(); setPose(Pose.STANDING);
            setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY); arreterMouvement();
        }
    }

    private class RamasserGoal extends Goal {
        private ItemEntity objet; private int duree; private int attente;
        RamasserGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }
        @Override public boolean canUse() {
            if (reste || ecritureChatActive || --attente > 0) return false;
            attente = 8;
            objet = level().getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(9, 2, 9), NpcEntity.this::offert)
                    .stream().min(Comparator.comparingDouble(NpcEntity.this::distanceToSqr)).orElse(null);
            return objet != null;
        }
        @Override public boolean canContinueToUse() {
            return !reste && !ecritureChatActive && objet != null && offert(objet) && duree < 100;
        }
        @Override public void start() { duree = 0; activiteActuelle = "ramasse un objet au sol"; }
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void tick() {
            if (objet != null) {
                if (distanceToSqr(objet) < 9.0) getLookControl().setLookAt(objet.getX(), objet.getY() + 0.2, objet.getZ());
                setSprinting(false);
                if (duree++ % 10 == 0) getNavigation().moveTo(objet, 1.0);
            }
        }
        @Override public void stop() { objet = null; arreterMouvement(); }
    }

    private class DefendreGoal extends Goal {
        private Mob ennemi; private int recharge; private int attente;
        private float coteStrafe = 0.48F; private int changeStrafe = 22;
        private int bouclierTicks; private boolean aBouclier;
        DefendreGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }
        @Override public boolean canUse() {
            if (reste || --attente > 0) return false;
            attente = 6;
            ennemi = level().getEntitiesOfClass(Mob.class, getBoundingBox().inflate(12),
                    m -> m.isAlive() && m instanceof Enemy && !(m instanceof Creeper)
                            && (m.getTarget() instanceof Player
                                    || estFemme() && monstreAChasser(m) && hasLineOfSight(m)))
                    .stream().min(Comparator.comparingDouble(NpcEntity.this::distanceToSqr)).orElse(null);
            return ennemi != null;
        }
        @Override public boolean canContinueToUse() { return !reste && ennemi != null && ennemi.isAlive() && distanceToSqr(ennemi) < 18 * 18; }
        @Override public void start() {
            combatActif = true; ecritureChatActive = false; entityData.set(EN_ECRITURE, false); torcheSortie = false;
            ItemStack arme = choisirMeilleureArmeReelle();
            ItemStack bouclier = trouverBouclierReel();
            aBouclier = !bouclier.isEmpty();
            setItemSlot(EquipmentSlot.MAINHAND, arme); setDropChance(EquipmentSlot.MAINHAND, 0.0F);
            setItemSlot(EquipmentSlot.OFFHAND, bouclier); setDropChance(EquipmentSlot.OFFHAND, 0.0F);
            coteStrafe = random.nextBoolean() ? 0.48F : -0.48F; bouclierTicks = 0;
            activiteActuelle = "combat " + ennemi.getName().getString() + (arme.isEmpty() ? " à mains nues" : " avec " + arme.getHoverName().getString());
        }
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void tick() {
            getLookControl().setLookAt(ennemi.getEyePosition());
            double distSqr = distanceToSqr(ennemi);
            if (--changeStrafe <= 0) { coteStrafe = -coteStrafe; changeStrafe = 22 + random.nextInt(14); }
            if (bouclierTicks > 0 && --bouclierTicks == 0) stopUsingItem();
            if (distSqr > 18) {
                setSprinting(distSqr > 64);
                if (tickCount % 7 == 0) getNavigation().moveTo(ennemi, distSqr > 64 ? 1.05 : 1.0);
            } else {
                getNavigation().stop(); setSprinting(false);
                float avancer = distSqr < 4.5 ? -0.25F : distSqr > 10.5 ? 0.55F : 0.0F;
                getMoveControl().strafe(avancer, coteStrafe);
                if (onGround() && recharge <= 4 && recharge >= 1 && distSqr <= 12.0 && bouclierTicks == 0 && random.nextDouble() < 0.45) {
                    getJumpControl().jump();
                }
            }
            if (--recharge <= 0 && distSqr < 9.0) {
                if (bouclierTicks > 0) { stopUsingItem(); bouclierTicks = 0; }
                frapperCommeJoueur(ennemi, distSqr > 6.5 && isSprinting());
                recharge = getMainHandItem().isEmpty() ? 10 + random.nextInt(4) : 12 + random.nextInt(4);
                if (aBouclier && random.nextDouble() < 0.25) {
                    startUsingItem(InteractionHand.OFF_HAND); bouclierTicks = 7;
                }
            }
        }
        @Override public void stop() {
            stopUsingItem();
            setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
            combatActif = false; arreterMouvement(); ennemi = null;
        }
    }
}
