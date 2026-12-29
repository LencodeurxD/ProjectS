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
import net.minecraft.world.level.levelgen.Heightmap;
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
import net.minecraft.world.entity.ai.control.MoveControl;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.OpenDoorGoal;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.ai.util.LandRandomPos;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Chicken;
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
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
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
    public enum Geste { SALUER, RIRE, FRAPPER, REGARDER_AUTOUR, SAUTILLER, SNEAK_APPROCHE }

    private enum Mode { OBJECTIF, SOCIAL, ENNUI }
    public enum Emotion {
        CURIOSITE, ENTHOUSIASME, CONCENTRATION, FIERTE, INQUIETUDE, ENNUI, AFFECTION, FRUSTRATION
    }
    public enum ButLongTerme {
        CONSTRUIRE_BASE, EQUIPER_ET_AMELIORER
    }
    public enum EtapeMoyenTerme {
        CHOISIR_EMPLACEMENT, PREPARER_TERRAIN, COLLECTER_BOIS, CRAFTER_OUTILS, MINER_PIERRE, CONSTRUIRE_MURS, CONSTRUIRE_TOIT, BASE_TERMINEE
    }
    private enum Objectif {
        AUCUN, COUPER_BOIS, CRAFT_PLANCHES, MINER_PIERRE, POSER_BLOC_BASE, PREPARER_BASE, EXPLORER, CUEILLIR_FLEURS, OFFRIR_CADEAU, OBSERVER_JOUEUR, INVENTAIRE_PAUSE, ANALYSER_ENVIRONS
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
    Esprit esprit; // créé dans registerGoals
    Capacites.Tourner tourner;
    Capacites.Prospecter prospecter;
    BlockPos dernierEndroit; // le dernier bel endroit qu'elle a visité
    private UUID suit;
    private boolean reste;
    private Geste geste;
    private int gesteTicks;
    // Vitesses alignées sur la physique exacte du joueur en Minecraft 1.21.1 :
    // Un Mob applique zza = speed => accélération = speed² (vs 0.098 pour le joueur).
    // 0.313² ≈ 0.098 => marche ~4,32 blocs/s (identique au joueur).
    // En sprint, Vanilla multiplie MOVEMENT_SPEED par 1.3 (soit ×1.69 en carré) :
    // compensation 0.878 => (0.313 × 1.3 × 0.878)² ≈ 0.128 => sprint ~5,62 blocs/s (identique au joueur).
    private static final double VITESSE_ATTRIBUT_JOUEUR = 0.313;
    private static final float COMPENSATION_SPRINT = 0.878F;
    private static final double VITESSE_SNEAK = 0.55; // ~1,30 bloc/s (identique au sneak du joueur)
    private static final int TERRE_VOULUE = 8;
    private final SimpleContainer sac = new SimpleContainer(27);
    private Mob proie;
    private int terreAMiner;
    private boolean terreInfinie;
    private boolean minerPierre;
    private boolean suitParCommande;
    private long finSuivre;
    private int boisRestants;
    private boolean boisOrdreActif;
    private boolean boisInfini;
    private boolean boisOrdreDuJoueur;
    private boolean notifierPremierBois;
    private boolean nourritureOrdreActif;
    private boolean nourriturePourDonner = true;
    private UUID nourritureDemandeur;
    private String derniereTacheDemandee = "";
    private int hauteurDepart;
    private Geste gesteExpressif;
    private UUID gesteExpressifJoueur;
    private int gesteExpressifTicks;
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
    private final List<BlockPos> pointsRecents = new ArrayList<>();
    private float capExploration;
    private float baseYawScan;
    private float angleCoupOeil1;
    private float angleCoupOeil2;
    private float pitchCoupOeil1;
    private float pitchCoupOeil2;
    private int dureeCoupOeil1 = 10;
    private int dureeRegardTotal = 24;
    private boolean besoinScan;
    private int cooldownFoliage;
    private int secteursExploresDepuisRapport;
    private long dernierSecteur;
    private long debutMode;

    // Hiérarchie d'objectifs (long -> moyen -> court terme) + base réelle + émotions + chunks forcés
    private ButLongTerme butLongTerme = ButLongTerme.CONSTRUIRE_BASE;
    private EtapeMoyenTerme etapeMoyenTerme = EtapeMoyenTerme.CHOISIR_EMPLACEMENT;
    private String actionCourtTerme = "cherche un terrain plat pour la base";
    private BlockPos baseCentre;
    private int progressionBase;
    private int totalBlocsBase = 65;
    private String preferenceBois = "";
    private Emotion emotion = Emotion.CURIOSITE;
    private float intensiteEmotion = 0.6F;
    private long heureEmotion;
    private long prochainQuestionnement;
    private final Set<String> questionsDejaPosees = new HashSet<>();
    private final Set<ChunkPos> chunksCharges = new HashSet<>();
    private ChunkPos dernierChunkCharge;
    private long prochaineRechercheTerrain;
    private long prochaineRechercheArbre;
    private long prochaineRecherchePierre;
    private boolean accueilTermine;
    private boolean baseAutorisee;
    private UUID rejoindreJoueur;
    private int rejoindreTicks;
    private long heureFinAccueil;

    // Repères réellement vus (pour guider le joueur sans halluciner)
    private BlockPos dernierLacVu;
    private BlockPos dernierArbreVu;
    private BlockPos derniereFleurVue;
    private BlockPos dernierCoffreVu;

    // Guidage actif vers un vrai lieu demandé par le joueur
    private BlockPos guideCible;
    private UUID guideJoueur;
    private String guideNom;

    // Exploration persistante vers l'avant (quand le joueur dit "je te suis" / "montre la voie" / "explore")
    private BlockPos explorerCible;
    private BlockPos explorerDepart;
    private double explorerDirX = 1.0;
    private double explorerDirZ = 0.0;
    private int explorerEtapes;
    private int explorerDuree;
    private int explorerRecalcul;
    private UUID explorerJoueur;
    private boolean explorerPourTache;
    private BlockPos explorerDernierePos;
    private int explorerImmobileTicks;

    // Quantité de bois demandée explicitement dans le chat (ex: "10 bûche")
    private int derniereQuantiteBois;
    private long heureQuantiteBois;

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
        this.moveControl = new ControleurMarcheDouce(this);
        setPersistenceRequired();
        if (getNavigation() instanceof GroundPathNavigation nav) {
            nav.setCanOpenDoors(true);
            nav.setCanPassDoors(true);
            nav.setCanFloat(true);
        }
        setPathfindingMalus(PathType.WATER, -1.0F);
        setPathfindingMalus(PathType.WATER_BORDER, 16.0F);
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
                .add(Attributes.MOVEMENT_SPEED, VITESSE_ATTRIBUT_JOUEUR)
                .add(Attributes.ATTACK_DAMAGE, 2.0)
                .add(Attributes.FOLLOW_RANGE, 48)
                .add(Attributes.STEP_HEIGHT, 0.6);
    }

    @Override
    public void setSpeed(float speed) {
        // Compense le facteur ×1.3² de Vanilla lorsque isSprinting() est actif sur un Mob.
        float ajuste = (isSprinting() && speed > 0.0F) ? speed * COMPENSATION_SPRINT : speed;
        super.setSpeed(ajuste);
        setZza(ajuste);
    }

    private void synchroniserVitesseJoueur() {
        var attr = getAttribute(Attributes.MOVEMENT_SPEED);
        if (attr != null && Math.abs(attr.getBaseValue() - VITESSE_ATTRIBUT_JOUEUR) > 1.0E-4) {
            attr.setBaseValue(VITESSE_ATTRIBUT_JOUEUR);
        }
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
        private float elanYaw;
        private float elanPitch;

        ControleurRegardHumain(Mob mob) {
            super(mob);
        }

        @Override
        public void setLookAt(double x, double y, double z, float maxYaw, float maxPitch) {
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
            // Vanilla n'oublie la cible qu'après 2 ticks, soit avant la fin du délai de réaction
            this.lookAtCooldown = delaiReaction + 14;
        }

        @Override
        public void tick() {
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
                    // La tête prend de l'élan puis freine : pas de départ sec
                    elanYaw += Mth.clamp(pasYaw - elanYaw, -5.0F, 5.0F);
                    elanPitch += Mth.clamp(pasPitch - elanPitch, -4.0F, 4.0F);
                    mob.yHeadRot = mob.yHeadRot + elanYaw;
                    mob.setXRot(Mth.clamp(mob.getXRot() + elanPitch, -55.0F, 55.0F));
                    if (Math.abs(errYaw) < 6.0F) {
                        depassementYaw *= 0.45F;
                    } else {
                        depassementYaw *= 0.88F;
                    }
                }
                clampHeadRotationToBody();
            } else {
                elanYaw = 0.0F;
                elanPitch = 0.0F;
                // Retour très doux du regard vers l'horizon quand aucune cible active
                mob.setXRot(Mth.lerp(0.08F, mob.getXRot(), 0.0F));
                clampHeadRotationToBody();
            }
        }
    }

    /** Vanilla peut tourner un mob de 90° en un seul tick : on limite pour un virage lisible. */
    private static final class ControleurMarcheDouce extends MoveControl {
        ControleurMarcheDouce(Mob mob) {
            super(mob);
        }

        @Override
        protected float rotlerp(float depart, float cible, float maximum) {
            float ecart = Math.abs(Mth.wrapDegrees(cible - depart));
            float pas = Mth.clamp(ecart * 0.45F, 6.0F, 32.0F);
            return super.rotlerp(depart, cible, Math.min(maximum, pas));
        }
    }

    @Override
    protected BodyRotationControl createBodyControl() {
        return new BodyRotationControl(this) {
            @Override
            public void clientTick() {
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
                        yBodyRot = Mth.rotLerp(0.16F, yBodyRot, yHeadRot - Math.signum(ecart) * 26.0F);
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
        goalSelector.addGoal(3, new Sortir(this));          // trou : elle remonte seule
        goalSelector.addGoal(4, new AttaquerGoal());
        goalSelector.addGoal(5, new DefendreGoal());
        goalSelector.addGoal(6, new EcrireChatGoal());      // 100 % figée pendant "est en train d'écrire..."
        goalSelector.addGoal(7, new GuiderJoueurGoal());    // amène le joueur à un VRAI repère (lac, arbre, coffre...)
        goalSelector.addGoal(7, new RejoindreJoueurGoal()); // revient/nage vers le joueur sur demande [VIENS] ou rappel
        goalSelector.addGoal(7, new ExplorerGoal());        // ouvre la voie vers l'avant sans tourner en rond
        goalSelector.addGoal(7, tourner = new Capacites.Tourner(this));
        goalSelector.addGoal(7, prospecter = new Capacites.Prospecter(this));
        goalSelector.addGoal(8, new ArriveeJoueurGoal());   // regarde autour puis vers le joueur à l'apparition
        goalSelector.addGoal(9, new CouperBoisOrdreGoal()); // ordre explicite couper du bois (ponctuel ou continu)
        goalSelector.addGoal(9, new MinerGoal());           // ordre explicite miner de la terre (ponctuel ou continu)
        goalSelector.addGoal(9, new ChercherNourritureGoal()); // vraie recherche de nourriture (sac, sol, cultures, chasse)
        goalSelector.addGoal(10, new GesteExpressifGoal()); // gestes spontanés choisis par l'IA (sautiller, sneak, regarder)
        goalSelector.addGoal(11, new RamasserGoal());       // ramasse cadeaux / butin
        goalSelector.addGoal(12, new SuivreGoal());         // ordre explicite /pnj suivre
        goalSelector.addGoal(12, new Calme(this));          // pause décidée par son esprit
        goalSelector.addGoal(13, new SocialAttenteGoal());  // attente naturelle après avoir parlé
        goalSelector.addGoal(13, esprit = new Esprit(this)); // Femme : ses propres décisions
        goalSelector.addGoal(15, new ObjectifGoal());       // bois -> craft planches, exploration, fleurs, cadeaux
        goalSelector.addGoal(16, new EnnuiGoal());          // ramasse feuilles/herbe/objets en attendant
    }

    public void configurer(String id, Reglages.Perso p) {
        perso = id;
        entityData.set(APPARENCE, p.apparence == null ? "steve" : p.apparence);
        setCustomName(Component.literal(p.nom));
        setCustomNameVisible(true);
        setInvulnerable(true);
        synchroniserVitesseJoueur();
        doitAccueillir = !estFemme();
        arriveeFaite = estFemme();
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
        suivre(joueur, true);
    }

    public void suivre(UUID joueur, boolean parCommande) {
        suit = joueur;
        suitParCommande = joueur != null && parCommande;
        finSuivre = (joueur != null && !parCommande) ? System.currentTimeMillis() + 55_000L : 0L;
        reste = false;
        guideCible = null;
        if (joueur != null) {
            explorerCible = null;
            explorerJoueur = null;
            explorerPourTache = false;
            explorerImmobileTicks = 0;
        }
        if (joueur == null) {
            arreterMouvement();
        }
    }

    /** Vrai quand le joueur a été proche depuis l'ordre de rester. */
    private boolean resteJoueurVu;

    public void rester() {
        suit = null;
        suitParCommande = false;
        finSuivre = 0L;
        reste = true;
        resteJoueurVu = false;
        guideCible = null;
        explorerCible = null;
        explorerJoueur = null;
        explorerPourTache = false;
        explorerImmobileTicks = 0;
        rejoindreJoueur = null;
        rejoindreTicks = 0;
        arreterMouvement();
    }

    public void marquerAccueilTermine() {
        if (!accueilTermine) {
            accueilTermine = true;
            heureFinAccueil = System.currentTimeMillis();
        }
    }

    public void autoriserBase() {
        accueilTermine = true;
        baseAutorisee = true;
    }

    /** Rejoint le joueur une seule fois (nage ou marche) sans verrouiller en /pnj suivre permanent. */
    public void rejoindre(ServerPlayer joueur) {
        if (joueur == null) return;
        abandonner();
        reste = false;
        suit = null;
        suitParCommande = false;
        finSuivre = 0L;
        guideCible = null;
        explorerCible = null;
        explorerJoueur = null;
        explorerPourTache = false;
        explorerImmobileTicks = 0;
        enAttenteReponse = false;
        if (mode == Mode.SOCIAL && !ecritureChatActive) changerMode(Mode.OBJECTIF);
        rejoindreJoueur = joueur.getUUID();
        rejoindreTicks = 20 * 90;
        activiteActuelle = "rejoint " + joueur.getGameProfile().getName();
    }

    private boolean estBiomeAquatique(BlockPos pos) {
        String path = level().getBiome(pos).unwrapKey().map(k -> k.location().getPath()).orElse("");
        return path.contains("ocean") || path.contains("river") || path.contains("deep_frozen");
    }

    private boolean trajetSansEau(BlockPos depart, BlockPos arrivee) {
        for (double t : new double[]{0.25, 0.5, 0.75}) {
            int x = (int) Math.round(Mth.lerp(t, depart.getX(), arrivee.getX()));
            int z = (int) Math.round(Mth.lerp(t, depart.getZ(), arrivee.getZ()));
            int y = (int) Math.round(Mth.lerp(t, depart.getY(), arrivee.getY()));
            BlockPos mid = new BlockPos(x, y, z);
            if (!level().getFluidState(mid).isEmpty() || !level().getFluidState(mid.below()).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    // ---------- Synchronisation exacte du gel chat (appelée par Cerveau.java) ----------

    public boolean estEnEcriture() {
        return entityData.get(EN_ECRITURE);
    }

    public void definirEcriture(boolean actif) {
        definirEcriture(actif, true);
    }

    public void definirEcriture(boolean actif, boolean attendreReponse) {
        long maintenant = System.currentTimeMillis();
        if (actif) {
            if (combatActif || proie != null || terreAMiner > 0 || boisOrdreActif) {
                return;
            }
            // Seulement l'indicateur « écrit... » : elle continue ce qu'elle faisait
            entityData.set(EN_ECRITURE, true);
            majEcriture = maintenant;
            enAttenteReponse = false;
        } else {
            boolean etaitEnEcriture = ecritureChatActive;
            ecritureChatActive = false;
            entityData.set(EN_ECRITURE, false);
            boolean joueurProche = level().getNearestPlayer(this, 20) != null;
            if (etaitEnEcriture && attendreReponse && joueurProche
                    && !boisOrdreActif && terreAMiner <= 0 && proie == null && guideCible == null) {
                enAttenteReponse = true;
                debutAttenteReponse = maintenant;
                changerMode(Mode.SOCIAL);
            } else {
                enAttenteReponse = false;
                if (mode == Mode.SOCIAL) changerMode(Mode.OBJECTIF);
            }
        }
    }

    private boolean enTrainDEcrire() {
        if (combatActif || proie != null || terreAMiner > 0 || boisOrdreActif) {
            ecritureChatActive = false;
            enAttenteReponse = false;
            if (entityData.get(EN_ECRITURE)) entityData.set(EN_ECRITURE, false);
            if (mode == Mode.SOCIAL) changerMode(Mode.OBJECTIF);
            return false;
        }
        // Sécurité : ne pas laisser « écrit... » affiché si le modèle ne répond jamais
        if (entityData.get(EN_ECRITURE) && System.currentTimeMillis() - majEcriture > 45_000L) {
            entityData.set(EN_ECRITURE, false);
        }
        // Sécurité si Cerveau ne rappelle pas (ex: crash serveur llama)
        if (ecritureChatActive && System.currentTimeMillis() - majEcriture > 45_000L) {
            ecritureChatActive = false;
            enAttenteReponse = false;
            entityData.set(EN_ECRITURE, false);
            if (mode == Mode.SOCIAL) changerMode(Mode.OBJECTIF);
            return false;
        }
        return ecritureChatActive;
    }

    private void appliquerGelEcriture() {
        arreterMouvement();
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

    // ---------- Exploration active vers l'avant ("je te suis" / "montre la voie" / "va devant") ----------

    public boolean estEnExploration() {
        return explorerCible != null;
    }

    public void noterQuantiteBois(int q) {
        if (q >= 1 && q <= 64) {
            derniereQuantiteBois = q;
            heureQuantiteBois = System.currentTimeMillis();
        }
    }

    public boolean demandeExplorer(String texte) {
        if (texte == null || texte.isBlank()) return false;
        String t = texte.toLowerCase(Locale.ROOT);
        if (t.matches("(?s).*(suis[- ]moi|viens derri[èe]re|reste l[àa]|arr[êe]te).*")) return false;
        return t.matches("(?s).*(va devant|passe devant|pars devant|part devant|avance devant|montre(?:\\s+moi|-moi)?\\s+la\\s+voie|ouvre la voie|je te suis|guide[- ]moi|explore devant|on explore|partons devant|en avant).*");
    }

    public void explorer(ServerPlayer joueur) {
        explorer(joueur, false);
    }

    /** Exploration rapide déclenchée par une tâche autonome : n'attend pas le joueur à 15 blocs. */
    void explorerPourTache(ServerPlayer joueur) {
        explorer(joueur, true);
    }

    private void explorer(ServerPlayer joueur, boolean pourTache) {
        abandonner();
        reste = false;
        suit = null;
        suitParCommande = false;
        finSuivre = 0L;
        guideCible = null;
        rejoindreJoueur = null;
        rejoindreTicks = 0;
        enAttenteReponse = false;
        if (mode == Mode.SOCIAL && !ecritureChatActive) changerMode(Mode.OBJECTIF);

        Vec3 look = (!pourTache && joueur != null && distanceToSqr(joueur) <= 24.0 * 24.0) ? joueur.getLookAngle() : getLookAngle();
        double lx = look.x;
        double lz = look.z;
        double len = Math.sqrt(lx * lx + lz * lz);
        if (len < 0.05) {
            double ang = random.nextDouble() * Math.PI * 2.0;
            lx = Math.cos(ang);
            lz = Math.sin(ang);
        } else {
            lx /= len;
            lz /= len;
        }
        explorerDepart = blockPosition().immutable();
        explorerDernierePos = explorerDepart;
        explorerDirX = lx;
        explorerDirZ = lz;
        explorerEtapes = pourTache ? 1 : 2;
        explorerDuree = 0;
        explorerImmobileTicks = 0;
        explorerRecalcul = 0;
        explorerPourTache = pourTache;
        explorerJoueur = joueur == null ? null : joueur.getUUID();
        explorerCible = choisirEtapeExploration(explorerDirX, explorerDirZ, pourTache ? 20 : 28);
        if (explorerCible == null) {
            explorerPourTache = false;
            explorerJoueur = null;
            noter("tu ne trouves pas de terrain dégagé devant toi pour avancer");
            return;
        }
        int dist = (int) Math.round(Math.sqrt(explorerCible.distSqr(blockPosition())));
        activiteActuelle = "ouvre la voie vers l'avant (" + dist + " blocs)";
        actionCourtTerme = activiteActuelle;
        noter("tu ouvres activement la voie devant le joueur vers une nouvelle zone (environ " + dist + " blocs devant)");
    }

    private BlockPos choisirEtapeExploration(double dx, double dz, int distanceBase) {
        Level lvl = level();
        BlockPos moi = blockPosition();
        double[] angles = {0.0, 0.52, -0.52, 1.05, -1.05};
        int[] dists = {distanceBase, Math.max(18, distanceBase - 8), 16};
        for (int dist : dists) {
            for (double a : angles) {
                double cos = Math.cos(a);
                double sin = Math.sin(a);
                double vx = dx * cos - dz * sin;
                double vz = dx * sin + dz * cos;
                int tx = moi.getX() + Mth.floor(vx * dist);
                int tz = moi.getZ() + Mth.floor(vz * dist);
                for (int dy = 12; dy >= -12; dy--) {
                    int ty = moi.getY() + dy;
                    BlockPos sol = new BlockPos(tx, ty - 1, tz);
                    BlockPos pieds = new BlockPos(tx, ty, tz);
                    BlockPos tete = new BlockPos(tx, ty + 1, tz);
                    if (!lvl.getBlockState(sol).getCollisionShape(lvl, sol).isEmpty()
                            && lvl.getBlockState(sol).getFluidState().isEmpty()
                            && lvl.getBlockState(pieds).getCollisionShape(lvl, pieds).isEmpty()
                            && lvl.getBlockState(pieds).getFluidState().isEmpty()
                            && lvl.getBlockState(tete).getCollisionShape(lvl, tete).isEmpty()
                            && pieds.distSqr(moi) >= 100.0) {
                        return pieds.immutable();
                    }
                }
            }
        }
        return moi.offset(Mth.floor(dx * 20), 0, Mth.floor(dz * 20)).immutable();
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

        if (dernierEndroit != null && t.matches("(?s).*(endroit|spot|coin|emplacement|place).*")) {
            nomLieu = "l'endroit que tu as repéré";
            cible = dernierEndroit;
        } else if (t.matches("(?s).*(lac|[ée]tang|rivi[èe]re|eau|mer).*")) {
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
        suitParCommande = false;
        finSuivre = 0L;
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
            BlockPos lac = chercherBordDeLac(24);
            if (lac != null) dernierLacVu = lac;
        }
        if (dernierArbreVu == null || !level().getBlockState(dernierArbreVu).is(BlockTags.LOGS) || dernierArbreVu.distSqr(moi) > 48 * 48) {
            BlockPos arbre = chercherArbreRapide(18);
            if (arbre != null) dernierArbreVu = arbre;
        }
        if (derniereFleurVue == null || !estFleurInstant(level().getBlockState(derniereFleurVue)) || derniereFleurVue.distSqr(moi) > 32 * 32) {
            BlockPos fleur = chercherFleurRapide(14);
            if (fleur != null) derniereFleurVue = fleur;
        }
        if (dernierCoffreVu == null || dernierCoffreVu.distSqr(moi) > 48 * 48) {
            BlockPos st = chercherStationRapide(16);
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
        if (!isInWater() && (!level().getFluidState(pos).isEmpty() || !level().getFluidState(pos.below()).isEmpty())) {
            return false;
        }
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
        for (int dy = 1; dy <= 10; dy++) {
            BlockState haut = level().getBlockState(pos.above(dy));
            if (haut.is(BlockTags.LEAVES)) return true;
            if (!haut.is(BlockTags.LOGS)) break;
        }
        return level().getBlockState(pos.above()).is(BlockTags.LOGS);
    }

    private boolean estFleurInstant(BlockState etat) {
        if (etat.is(Blocks.WITHER_ROSE)) return false;
        return etat.is(BlockTags.SMALL_FLOWERS)
                || etat.is(Blocks.SUNFLOWER)
                || etat.is(Blocks.LILAC)
                || etat.is(Blocks.ROSE_BUSH)
                || etat.is(Blocks.PEONY);
    }

    private boolean estHerbeInstant(BlockState etat) {
        return etat.is(Blocks.SHORT_GRASS)
                || etat.is(Blocks.TALL_GRASS)
                || etat.is(Blocks.FERN)
                || etat.is(Blocks.LARGE_FERN)
                || etat.is(Blocks.DEAD_BUSH);
    }

    private boolean estBlocInstantane(BlockState etat) {
        return estFleurInstant(etat) || estHerbeInstant(etat);
    }

    private void casserInstantaneEnMarchant(BlockPos pos, boolean versCadeaux) {
        if (pos == null) return;
        BlockState etat = level().getBlockState(pos);
        if (!estBlocInstantane(etat)) return;
        if (esprit.protege(pos)) return; // ce qu'elle a planté
        swing(InteractionHand.MAIN_HAND);
        level().levelEvent(2001, pos, Block.getId(etat));
        if (versCadeaux && estFleurInstant(etat)) {
            cadeaux.addItem(new ItemStack(etat.getBlock()));
        } else if (level() instanceof ServerLevel monde) {
            for (ItemStack drop : Block.getDrops(etat, monde, pos, null)) {
                sac.addItem(drop);
            }
        }
        level().destroyBlock(pos, false);
    }

    private boolean estDansZoneBase(BlockPos p) {
        if (baseCentre == null) return false;
        return Math.abs(p.getX() - baseCentre.getX()) <= 2
                && Math.abs(p.getZ() - baseCentre.getZ()) <= 2
                && p.getY() >= baseCentre.getY() && p.getY() <= baseCentre.getY() + 3;
    }

    private void multitacheFoliageEnMarchant() {
        if (cooldownFoliage > 0) {
            cooldownFoliage--;
            return;
        }
        // Zéro tonte d'herbe gratuite ! Seule Femme cueille une vraie fleur en passant pour lui offrir (max 2).
        if (!estFemme() || ecritureChatActive || combatActif || isCrouching() || reste || isInWater()) return;
        if (compterFleurs(cadeaux) >= 2) return;
        BlockPos pieds = blockPosition();
        BlockPos devant = pieds.relative(getDirection());
        BlockPos[] candidats = { pieds, devant };
        for (BlockPos p : candidats) {
            BlockState etat = level().getBlockState(p);
            if (estFleurInstant(etat)) {
                casserInstantaneEnMarchant(p, true);
                cooldownFoliage = 20;
                return;
            }
        }
    }

    private BlockPos chercherArbreRapide(int rayon) {
        BlockPos moi = blockPosition();
        BlockPos meilleur = null;
        double distMin = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -2, -rayon), moi.offset(rayon, 4, rayon))) {
            if (estPositionBloquee(p) || !estBucheNaturelle(p)) continue;
            BlockState bas = level().getBlockState(p.below());
            if (!bas.is(BlockTags.DIRT) && !bas.is(BlockTags.LOGS)) continue;
            double d = p.distSqr(moi);
            if (d < distMin && d > 4) {
                meilleur = p.immutable();
                distMin = d;
            }
        }
        return meilleur;
    }

    private BlockPos chercherFleurRapide(int rayon) {
        BlockPos moi = blockPosition();
        BlockPos meilleur = null;
        double distMin = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -2, -rayon), moi.offset(rayon, 2, rayon))) {
            if (estPositionBloquee(p) || !estFleurInstant(level().getBlockState(p))) continue;
            double d = p.distSqr(moi);
            if (d < distMin) {
                meilleur = p.immutable();
                distMin = d;
            }
        }
        return meilleur;
    }

    private BlockPos chercherStationRapide(int rayon) {
        BlockPos moi = blockPosition();
        BlockPos meilleur = null;
        double distMin = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -2, -rayon), moi.offset(rayon, 2, rayon))) {
            if (estPositionBloquee(p)) continue;
            BlockState s = level().getBlockState(p);
            if (s.is(Blocks.CHEST) || s.is(Blocks.BARREL) || s.is(Blocks.FURNACE)
                    || s.is(Blocks.BLAST_FURNACE) || s.is(Blocks.SMOKER) || s.is(Blocks.CRAFTING_TABLE)) {
                double d = p.distSqr(moi);
                if (d < distMin) {
                    meilleur = p.immutable();
                    distMin = d;
                }
            }
        }
        return meilleur;
    }

    private void enregistrerPointRecent(BlockPos pos) {
        if (pos == null) return;
        pointsRecents.add(pos.immutable());
        if (pointsRecents.size() > 6) pointsRecents.remove(0);
    }

    private boolean estProchePointRecent(BlockPos pos, double rayonMin) {
        double r2 = rayonMin * rayonMin;
        for (BlockPos p : pointsRecents) {
            if (p.distSqr(pos) < r2) return true;
        }
        return false;
    }

    /** Trouve le sol marchable près d'un tronc (rayon 1 puis 2 si pente/eau/autres troncs bloquent le bord). */
    private BlockPos trouverSolAutour(BlockPos cible) {
        for (int r = 1; r <= 2; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    for (int dy = 2; dy >= -3; dy--) {
                        BlockPos pied = cible.offset(dx, dy, dz);
                        if (!level().getFluidState(pied).isEmpty() || !level().getFluidState(pied.below()).isEmpty()) continue;
                        if (!level().getBlockState(pied).getCollisionShape(level(), pied).isEmpty()) continue;
                        if (!level().getBlockState(pied.above()).getCollisionShape(level(), pied.above()).isEmpty()) continue;
                        if (!level().getBlockState(pied.below()).getCollisionShape(level(), pied.below()).isEmpty()) {
                            return pied.immutable();
                        }
                    }
                }
            }
        }
        return null;
    }

    /** Vraie ligne de vue depuis ses yeux : les feuilles et murs bloquent le regard (aucun X-ray). */
    private boolean voitBloc(BlockPos cible) {
        if (cible == null) return false;
        BlockHitResult hit = level().clip(new ClipContext(
                getEyePosition(), Vec3.atCenterOf(cible),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, this));
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(cible);
    }

    /** Regarde uniquement ce qui touche la bûche qu'elle vient de casser (pas de BFS à travers l'arbre caché). */
    private BlockPos chercherBucheAdjacenteVisible(BlockPos centre) {
        BlockPos meilleure = null;
        double scoreMin = Double.MAX_VALUE;
        for (int dy = 1; dy >= -1; dy--) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    BlockPos voisin = centre.offset(dx, dy, dz);
                    if (estPositionBloquee(voisin) || !level().getBlockState(voisin).is(BlockTags.LOGS)) continue;
                    if (!voitBloc(voisin) && voisin.distSqr(centre) > 2.1) continue;
                    double score = distanceToSqr(Vec3.atCenterOf(voisin)) + (dy < 0 ? 4.0 : 0.0);
                    if (score < scoreMin) {
                        scoreMin = score;
                        meilleure = voisin.immutable();
                    }
                }
            }
        }
        return meilleure;
    }

    /** Cherche une feuille à portée de bras qui bouche la vue vers le haut ou autour de l'entaille. */
    private BlockPos chercherFeuilleQuiBloque(BlockPos centre) {
        BlockPos oeilPos = BlockPos.containing(getEyePosition());
        BlockPos meilleure = null;
        double dMin = Double.MAX_VALUE;
        for (int dy = 2; dy >= 0; dy--) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    BlockPos p = centre.offset(dx, dy, dz);
                    if (!level().getBlockState(p).is(BlockTags.LEAVES)) continue;
                    if (p.distSqr(oeilPos) > 16.0) continue;
                    double d = p.distSqr(oeilPos);
                    if (d < dMin) {
                        dMin = d;
                        meilleure = p.immutable();
                    }
                }
            }
        }
        return meilleure;
    }

    /** Vérifie s'il y a du feuillage proche indiquant qu'une branche peut encore être cachée au-dessus. */
    private boolean voitFeuillageAutour(BlockPos centre) {
        for (int dy = 0; dy <= 3; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos p = centre.offset(dx, dy, dz);
                    if (level().getBlockState(p).is(BlockTags.LEAVES) && voitBloc(p)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Choisit un autre angle de vue autour de l'arbre pour inspecter le côté caché comme un humain. */
    private BlockPos choisirAngleInspection(BlockPos centre, int etape) {
        int[][] offsets = { { 4, 0 }, { -4, 0 }, { 0, 4 }, { 0, -4 } };
        for (int i = 0; i < offsets.length; i++) {
            int[] off = offsets[(etape + i) % offsets.length];
            BlockPos test = centre.offset(off[0], 0, off[1]);
            for (int dy = 3; dy >= -4; dy--) {
                BlockPos pied = test.offset(0, dy, 0);
                if (!level().getBlockState(pied).getCollisionShape(level(), pied).isEmpty()) continue;
                if (!level().getBlockState(pied.above()).getCollisionShape(level(), pied.above()).isEmpty()) continue;
                if (!level().getBlockState(pied.below()).getCollisionShape(level(), pied.below()).isEmpty()) {
                    return pied.immutable();
                }
            }
        }
        return null;
    }

    /** Après s'être déplacée vers un autre angle, cherche seulement les bûches réellement visibles de ce point de vue. */
    private BlockPos chercherBucheVisibleAutour(BlockPos centre) {
        BlockPos meilleure = null;
        double dMin = Double.MAX_VALUE;
        for (int dy = 0; dy <= 7; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    BlockPos p = centre.offset(dx, dy, dz);
                    if (estPositionBloquee(p) || !level().getBlockState(p).is(BlockTags.LOGS)) continue;
                    if (!voitBloc(p)) continue;
                    double d = distanceToSqr(Vec3.atCenterOf(p));
                    if (d < dMin) {
                        dMin = d;
                        meilleure = p.immutable();
                    }
                }
            }
        }
        return meilleure;
    }

    private BlockPos chercherArbreNaturel(int rayon) {
        BlockPos moi = blockPosition();
        // Une seule entrée par tronc (x, z) en gardant la bûche la plus basse : évite d'épuiser les essais sur un seul arbre inaccessible.
        Map<Long, BlockPos> troncs = new HashMap<>();
        int brut = 0;
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -10, -rayon), moi.offset(rayon, 14, rayon))) {
            if (estPositionBloquee(p) || !estBucheNaturelle(p)) continue;
            BlockState bas = level().getBlockState(p.below());
            if (!bas.is(BlockTags.DIRT) && !bas.is(BlockTags.LOGS) && !bas.is(Blocks.MUD)
                    && !bas.is(Blocks.MOSS_BLOCK) && !bas.is(Blocks.SAND) && !bas.is(Blocks.GRAVEL)
                    && !bas.is(Blocks.CLAY) && !bas.is(Blocks.WATER) && !bas.isAir()) continue;
            brut++;
            long cle = (((long) p.getX()) << 32) ^ (p.getZ() & 0xFFFFFFFFL);
            BlockPos existant = troncs.get(cle);
            if (existant == null || p.getY() < existant.getY()) {
                troncs.put(cle, p.immutable());
            }
        }
        List<BlockPos> candidats = new ArrayList<>(troncs.values());
        candidats.sort(Comparator.comparingDouble(p -> p.distSqr(moi)));
        int essais = 0;
        for (BlockPos p : candidats) {
            if (p.distSqr(moi) <= 16.0) return p; // arbre déjà à portée de main
            if (essais++ >= 48) break;
            BlockPos sol = trouverSolAutour(p);
            Path chemin = getNavigation().createPath(sol != null ? sol : p, sol != null ? 1 : 2);
            if (chemin != null && chemin.canReach()) return p;
        }
        // Approche partielle : si la pente/rive empêche un chemin exact, elle s'approche des 12 troncs les plus proches au lieu de geler.
        int approche = 0;
        for (BlockPos p : candidats) {
            if (approche++ >= 12) break;
            BlockPos sol = trouverSolAutour(p);
            if (sol == null) continue;
            Path chemin = getNavigation().createPath(sol, 3);
            if (chemin != null && chemin.getNodeCount() > 1) return p;
        }
        if (boisOrdreActif) {
            NpcLlama.LOG.info("[bois] aucun tronc atteignable (rayon={}, buches={}, troncs={}, essais={}, pos={})",
                    rayon, brut, candidats.size(), essais, moi.toShortString());
        }
        return null;
    }

    private BlockPos chercherFleurAccessible(int rayon) {
        BlockPos moi = blockPosition();
        List<BlockPos> candidats = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -2, -rayon), moi.offset(rayon, 2, rayon))) {
            if (estFleurInstant(level().getBlockState(p)) && !estPositionBloquee(p)) {
                candidats.add(p.immutable());
            }
        }
        candidats.sort(Comparator.comparingDouble(p -> p.distSqr(moi)));
        int essais = 0;
        for (BlockPos p : candidats) {
            if (essais++ >= 6) break;
            Path chemin = getNavigation().createPath(p, 0);
            if (chemin != null && chemin.canReach()) return p;
        }
        return null;
    }

    private BlockPos chercherBloc(Block type, int rayon) {
        BlockPos moi = blockPosition();
        List<BlockPos> candidats = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -2, -rayon), moi.offset(rayon, 2, rayon))) {
            if (level().getBlockState(p).is(type) && !estPositionBloquee(p)) {
                candidats.add(p.immutable());
            }
        }
        candidats.sort(Comparator.comparingDouble(p -> p.distSqr(moi)));
        int essais = 0;
        for (BlockPos p : candidats) {
            if (essais++ >= 4) break;
            Path chemin = getNavigation().createPath(p, 1);
            if (chemin != null && chemin.canReach()) return p;
        }
        return null;
    }

    private BlockPos chercherStationBase(int rayon) {
        BlockPos moi = blockPosition();
        List<BlockPos> candidats = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -2, -rayon), moi.offset(rayon, 2, rayon))) {
            if (estPositionBloquee(p)) continue;
            BlockState s = level().getBlockState(p);
            if (s.is(Blocks.CHEST) || s.is(Blocks.BARREL) || s.is(Blocks.FURNACE)
                    || s.is(Blocks.BLAST_FURNACE) || s.is(Blocks.SMOKER) || s.is(Blocks.CRAFTING_TABLE)) {
                candidats.add(p.immutable());
            }
        }
        candidats.sort(Comparator.comparingDouble(p -> p.distSqr(moi)));
        int essais = 0;
        for (BlockPos p : candidats) {
            if (essais++ >= 4) break;
            Path chemin = getNavigation().createPath(p, 1);
            if (chemin != null && chemin.canReach()) return p;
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
        boolean toutDemande = t.matches("(?s).*(tout|affaires|stuff|sac|trucs|choses|[çc]a|rends[- ]les|donne[- ]les).*")
                || t.matches("(?s).*(rends?|redonne)[- ](moi|nous)\\W*");
        List<ItemStack> donnees = new ArrayList<>();
        for (SimpleContainer c : poches()) { // vérifie sac ET cadeaux (butin de chasse inclus)
            List<Integer> nommes = new ArrayList<>();
            List<Integer> tous = new ArrayList<>();
            for (int i = 0; i < c.getContainerSize(); i++) {
                ItemStack pile = c.getItem(i);
                if (pile.isEmpty()) continue;
                tous.add(i);
                if (t.contains(pile.getHoverName().getString().toLowerCase(Locale.ROOT))) nommes.add(i);
            }
            List<Integer> aRendre = !nommes.isEmpty() ? nommes : toutDemande ? tous : List.of();
            for (int i : aRendre) {
                ItemStack pile = c.removeItemNoUpdate(i);
                if (!pile.isEmpty()) {
                    donnees.add(pile.copy());
                    joueur.getInventory().add(pile);
                    if (!pile.isEmpty()) joueur.drop(pile, false);
                }
            }
            if (!aRendre.isEmpty()) c.setChanged();
        }
        if (donnees.isEmpty()) {
            noter("ton sac et tes cadeaux sont vides : tu n'as rien donné à " + joueur.getGameProfile().getName());
            return;
        }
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
        if (tourner != null) tourner.arreter();
        if (prospecter != null) prospecter.arreter();
        proie = null;
        chasse = false;
        terreAMiner = 0;
        terreInfinie = false;
        minerPierre = false;
        suit = null;
        suitParCommande = false;
        finSuivre = 0L;
        boisOrdreActif = false;
        boisInfini = false;
        boisOrdreDuJoueur = false;
        boisRestants = 0;
        nourritureOrdreActif = false;
        nourritureDemandeur = null;
        guideCible = null;
        rejoindreJoueur = null;
        rejoindreTicks = 0;
        explorerCible = null;
        explorerJoueur = null;
        explorerPourTache = false;
        explorerImmobileTicks = 0;
        gesteExpressif = null;
        gesteExpressifTicks = 0;
        enAttenteReponse = false;
        if (mode == Mode.SOCIAL && !ecritureChatActive) changerMode(Mode.OBJECTIF);
        setPose(Pose.STANDING);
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
        miner(joueur, false);
    }

    public void miner(ServerPlayer joueur, boolean continuerMax) {
        abandonner();
        reste = false;
        suit = null;
        suitParCommande = false;
        finSuivre = 0L;
        enAttenteReponse = false;
        demandeur = joueur.getUUID();
        resultat = null;
        minerPierre = false;
        terreInfinie = continuerMax;
        terreAMiner = continuerMax ? 999 : TERRE_VOULUE;
        derniereTacheDemandee = "terre";
        hauteurDepart = blockPosition().getY();
        activiteActuelle = continuerMax ? "mine de la terre en continu" : "mine de la terre";
    }

    public void minerPierre(ServerPlayer joueur, boolean continuerMax) {
        if (joueur == null) return;
        abandonner();
        reste = false;
        suit = null;
        suitParCommande = false;
        finSuivre = 0L;
        enAttenteReponse = false;
        demandeur = joueur.getUUID();
        resultat = null;
        minerPierre = true;
        terreInfinie = continuerMax;
        terreAMiner = continuerMax ? 999 : TERRE_VOULUE;
        derniereTacheDemandee = "pierre";
        hauteurDepart = blockPosition().getY();
        activiteActuelle = continuerMax ? "mine de la pierre en continu" : "mine de la pierre";
    }

    public void couperBois(ServerPlayer joueur, boolean continuerMax) {
        couperBois(joueur, continuerMax, true);
    }

    public void couperBois(ServerPlayer joueur, boolean continuerMax, boolean parJoueur) {
        int quantite = 0;
        if (derniereQuantiteBois > 0 && System.currentTimeMillis() - heureQuantiteBois < 25_000L) {
            quantite = derniereQuantiteBois;
        }
        derniereQuantiteBois = 0;
        couperBois(joueur, continuerMax, parJoueur, quantite);
    }

    public void couperBois(ServerPlayer joueur, boolean continuerMax, boolean parJoueur, int quantite) {
        if (joueur == null) return;
        abandonner();
        reste = false;
        suit = null;
        suitParCommande = false;
        finSuivre = 0L;
        enAttenteReponse = false;
        demandeur = joueur.getUUID();
        resultat = null;
        boisOrdreActif = true;
        boisInfini = continuerMax;
        boisOrdreDuJoueur = parJoueur;
        int nb = (quantite >= 1 && quantite <= 64) ? Math.min(32, quantite) : 4;
        boisRestants = continuerMax ? 999 : nb;
        notifierPremierBois = parJoueur;
        derniereTacheDemandee = "bois";
        activiteActuelle = continuerMax ? "coupe du bois en continu" : "coupe du bois (" + nb + " bûches)";
    }

    public void continuerTacheMax(ServerPlayer joueur) {
        if ("terre".equals(derniereTacheDemandee)) {
            miner(joueur, true);
        } else {
            couperBois(joueur, true);
        }
    }


    /** Applique une émotion retournée par le modèle ou la conscience continue. */
    public void appliquerEmotionParNom(String nom, float intensite) {
        if (nom == null || nom.isBlank()) return;
        Emotion cible = switch (nom.toLowerCase(Locale.ROOT).trim()) {
            case "enthousiasme" -> Emotion.ENTHOUSIASME;
            case "concentration" -> Emotion.CONCENTRATION;
            case "fierte", "fierté" -> Emotion.FIERTE;
            case "inquietude", "inquiétude" -> Emotion.INQUIETUDE;
            case "ennui" -> Emotion.ENNUI;
            case "affection" -> Emotion.AFFECTION;
            case "frustration" -> Emotion.FRUSTRATION;
            default -> Emotion.CURIOSITE;
        };
        definirEmotion(cible, intensite);
    }

    /** Démarre la vraie recherche de nourriture (sac -> sol -> baies/cultures/melons -> chasse). */
    public void chercherNourriture(ServerPlayer joueur, String mode) {
        abandonner();
        reste = false;
        suit = null;
        suitParCommande = false;
        finSuivre = 0L;
        enAttenteReponse = false;
        resultat = null;
        nourritureOrdreActif = true;
        nourriturePourDonner = !"garder".equalsIgnoreCase(mode);
        nourritureDemandeur = joueur == null ? null : joueur.getUUID();
        demandeur = nourritureDemandeur;
        intention = nourriturePourDonner ? "trouver de la nourriture pour le joueur" : "faire des réserves de nourriture";
        activiteActuelle = "cherche de la nourriture";
        actionCourtTerme = activiteActuelle;
    }

    /** Exécute une liste d'actions structurées comprises directement par le LLM (plus de regex rigides). */
    public void executerActionsStructurees(ServerPlayer joueur, List<Actions.Action> actions) {
        if (actions == null || actions.isEmpty()) return;
        boolean tachePrincipale = actions.stream().anyMatch(a -> {
            String t = a.type();
            return "COLLECTER".equals(t) || "CHERCHER_NOURRITURE".equals(t)
                    || "CONSTRUIRE_BASE".equals(t) || "ATTAQUER".equals(t) || "GUIDER".equals(t);
        });
        for (Actions.Action act : actions) {
            if (tachePrincipale && "DEPLACER".equals(act.type())) {
                continue;
            }
            if (explorerCible != null && "GESTE".equals(act.type())) {
                continue;
            }
            switch (act.type()) {
                case "STOP" -> abandonner();
                case "CHERCHER_NOURRITURE" -> chercherNourriture(joueur, act.modeOuDefaut("donner"));
                case "COLLECTER" -> {
                    String res = act.cibleOuDefaut("bois").toLowerCase(Locale.ROOT);
                    boolean max = "max".equalsIgnoreCase(act.mode());
                    if (res.contains("nourriture") || res.contains("manger") || res.contains("baie")
                            || res.contains("carotte") || res.contains("patate") || res.contains("melon")) {
                        chercherNourriture(joueur, "donner");
                    } else if (res.contains("terre") || res.contains("dirt")) {
                        if (joueur != null) miner(joueur, max);
                    } else if (res.contains("pierre") || res.contains("roche") || res.contains("cobble")
                            || res.contains("caillou") || res.contains("minerai") || res.contains("fer")
                            || res.contains("charbon") || res.contains("stone") || res.contains("ore")) {
                        if (joueur != null) minerPierre(joueur, max);
                    } else if (res.contains("fleur")) {
                        if (joueur != null) montrerLieu(joueur, "fleur");
                    } else {
                        if (joueur != null) couperBois(joueur, max, true);
                    }
                }
                case "DONNER" -> {
                    if (joueur != null) {
                        String cible = act.cibleOuDefaut("tout");
                        if ("nourriture".equalsIgnoreCase(cible)) {
                            donnerNourritureAuJoueur(joueur);
                        } else {
                            rendre(joueur, "donne-moi " + cible);
                        }
                    }
                }
                case "ATTAQUER" -> {
                    if (joueur != null && obeit(joueur, act.cibleOuDefaut("auto"), 0, true, false)) {
                        attaquer(joueur, act.cibleOuDefaut("auto"));
                    }
                }
                case "DEPLACER" -> {
                    String m = act.modeOuDefaut("rejoindre");
                    switch (m) {
                        case "suivre" -> { if (joueur != null) suivre(joueur.getUUID(), false); }
                        case "rester" -> rester();
                        case "rejoindre" -> { if (joueur != null) rejoindre(joueur); }
                        case "explorer" -> explorer(joueur);
                        default -> { }
                    }
                }
                case "GUIDER" -> {
                    if (joueur != null) {
                        montrerLieu(joueur, act.lieu().isEmpty() ? act.cible() : act.lieu());
                    }
                }
                case "CONSTRUIRE_BASE" -> autoriserBase();
                case "GESTE" -> {
                    switch (act.modeOuDefaut("saluer")) {
                        case "sautiller" -> lancerGesteExpressif(Geste.SAUTILLER, joueur, 46);
                        case "regarder_autour" -> lancerGesteExpressif(Geste.REGARDER_AUTOUR, joueur, 44);
                        case "sneak_approche" -> lancerGesteExpressif(Geste.SNEAK_APPROCHE, joueur, 54);
                        default -> lancerGesteExpressif(Geste.SALUER, joueur, 22);
                    }
                }
                default -> { }
            }
        }
    }

    private boolean donnerNourritureAuJoueur(ServerPlayer sp) {
        if (sp == null) return false;
        ItemStack pile = prendre(cadeaux, NpcEntity::bonneNourriture, 8);
        if (pile.isEmpty()) {
            pile = prendre(sac, NpcEntity::bonneNourriture, 8);
        }
        if (pile.isEmpty()) return false;
        if (distanceToSqr(sp) <= 25.0) {
            offrir(sp, pile);
            return true;
        }
        cadeaux.addItem(pile);
        return false;
    }

    /** Déclenche les gestes ou actions choisis librement par le modèle (via balises invisibles). */
    public void executerActionsModele(ServerPlayer joueur, List<String> actions) {
        if (actions == null || actions.isEmpty()) return;
        for (String act : actions) {
            switch (act) {
                case "STOP" -> abandonner();
                case "COUPER_BOIS_MAX" -> {
                    if (joueur != null) couperBois(joueur, true, false);
                }
                case "COUPER_BOIS" -> {
                    if (joueur != null) couperBois(joueur, false, false);
                }
                case "REGARDE_AUTOUR" -> lancerGesteExpressif(Geste.REGARDER_AUTOUR, joueur, 44);
                case "SAUTILLE" -> lancerGesteExpressif(Geste.SAUTILLER, joueur, 46);
                case "SNEAK_APPROCHE" -> lancerGesteExpressif(Geste.SNEAK_APPROCHE, joueur, 54);
                case "SALUT" -> lancerGesteExpressif(Geste.SALUER, joueur, 22);
                case "VIENS" -> {
                    if (joueur != null) rejoindre(joueur);
                }
                case "RESTE" -> rester();
                case "CONSTRUIRE_BASE" -> autoriserBase();
                default -> { }
            }
        }
    }

    /** Permet à Esprit de lancer un geste expressif complet (sautiller, sneak, regarder autour, double crouch). */
    void lancerGeste(Geste g, ServerPlayer joueur, int dureeTicks) {
        lancerGesteExpressif(g, joueur, dureeTicks);
    }

    boolean faitGeste() {
        return gesteExpressif != null && gesteExpressifTicks > 0;
    }

    private void lancerGesteExpressif(Geste g, ServerPlayer joueur, int dureeTicks) {
        if (ecritureChatActive || combatActif || proie != null || boisOrdreActif || terreAMiner > 0 || explorerCible != null) return;
        gesteExpressif = g;
        gesteExpressifJoueur = joueur == null ? null : joueur.getUUID();
        gesteExpressifTicks = dureeTicks;
        enAttenteReponse = false;
        if (mode == Mode.SOCIAL) changerMode(Mode.OBJECTIF);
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

    // ---------- Chargement de chunks (active comme un joueur même loin) ----------

    private void maintenirChunksCharges() {
        if (!(level() instanceof ServerLevel monde)) return;
        ChunkPos actuel = new ChunkPos(blockPosition());
        if (actuel.equals(dernierChunkCharge) && !chunksCharges.isEmpty()) return;
        Set<ChunkPos> voulus = new HashSet<>();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                voulus.add(new ChunkPos(actuel.x + dx, actuel.z + dz));
            }
        }
        Iterator<ChunkPos> it = chunksCharges.iterator();
        while (it.hasNext()) {
            ChunkPos cp = it.next();
            if (!voulus.contains(cp)) {
                monde.setChunkForced(cp.x, cp.z, false);
                it.remove();
            }
        }
        for (ChunkPos cp : voulus) {
            if (chunksCharges.add(cp)) {
                monde.setChunkForced(cp.x, cp.z, true);
            }
        }
        dernierChunkCharge = actuel;
    }

    private void dechargerChunks() {
        if (!(level() instanceof ServerLevel monde) || chunksCharges.isEmpty()) return;
        for (ChunkPos cp : chunksCharges) {
            monde.setChunkForced(cp.x, cp.z, false);
        }
        chunksCharges.clear();
        dernierChunkCharge = null;
    }

    @Override
    public void remove(RemovalReason reason) {
        if (!level().isClientSide()) dechargerChunks();
        super.remove(reason);
    }

    @Override
    public void die(DamageSource source) {
        if (!level().isClientSide()) dechargerChunks();
        super.die(source);
    }

    // ---------- Locator Bar bidirectionnelle (mêmes règles que Minecraft) ----------

    public static boolean estVisibleLocatorBar(Entity observateur, Entity cible) {
        if (observateur == null || cible == null || !cible.isAlive()) return false;
        if (!observateur.level().dimension().equals(cible.level().dimension())) return false;
        if (cible.isSpectator() || cible.isInvisible()) return false;
        return !cible.isShiftKeyDown() && !cible.isCrouching();
    }

    private String directionCardinale(double dx, double dz) {
        double angle = Math.toDegrees(Math.atan2(dz, dx)); // 0=est, 90=sud, -90=nord, ±180=ouest
        if (angle >= -22.5 && angle < 22.5) return "est";
        if (angle >= 22.5 && angle < 67.5) return "sud-est";
        if (angle >= 67.5 && angle < 112.5) return "sud";
        if (angle >= 112.5 && angle < 157.5) return "sud-ouest";
        if (angle >= -67.5 && angle < -22.5) return "nord-est";
        if (angle >= -112.5 && angle < -67.5) return "nord";
        if (angle >= -157.5 && angle < -112.5) return "nord-ouest";
        return "ouest";
    }

    public String localisationBarre(ServerPlayer joueur) {
        if (joueur == null) return "aucun joueur en ligne";
        if (!level().dimension().equals(joueur.level().dimension())) {
            return "invisible sur la Locator Bar (autre dimension)";
        }
        if (!estVisibleLocatorBar(this, joueur)) {
            return "invisible sur la Locator Bar (masqué/accroupi)";
        }
        double dx = joueur.getX() - getX();
        double dz = joueur.getZ() - getZ();
        int dist = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
        if (dist <= 6) return "juste à côté de toi (~" + dist + " blocs)";
        return "visible sur la Locator Bar : " + directionCardinale(dx, dz) + ", ~" + dist + " blocs";
    }

    /** Retourne une barre compacte style Locator Bar pour l'ActionBar du joueur (null si masquée ou tout près). */
    public String ligneLocatorBarPourJoueur(ServerPlayer joueur) {
        if (!estVisibleLocatorBar(joueur, this)) return null;
        double dx = getX() - joueur.getX();
        double dz = getZ() - joueur.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < 8.0) return null;
        float capVersPnj = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        float rel = Mth.wrapDegrees(capVersPnj - joueur.getYRot());
        int demi = 8;
        int pos = Mth.clamp(Math.round(rel / 12.0F) + demi, 0, demi * 2);
        StringBuilder sb = new StringBuilder();
        sb.append(rel < -96.0F ? "◀ " : "  ");
        for (int i = 0; i <= demi * 2; i++) {
            if (i == pos) sb.append("●");
            else if (i == demi) sb.append("│");
            else sb.append("·");
        }
        sb.append(rel > 96.0F ? " ▶ " : "   ");
        sb.append(getName().getString()).append(" · ").append(Math.round(dist)).append("m");
        return sb.toString();
    }

    public String resumeOrientationPourCommande(ServerPlayer joueur) {
        String dim = level().dimension().location().getPath();
        String base = baseCentre == null ? "non choisie" : baseCentre.getX() + "," + baseCentre.getY() + "," + baseCentre.getZ();
        String loc = estVisibleLocatorBar(joueur, this)
                ? directionCardinale(getX() - joueur.getX(), getZ() - joueur.getZ()) + ", ~"
                        + Math.round(Math.sqrt(distanceToSqr(joueur))) + " blocs"
                : "masqué (accroupi/invisible/autre dimension)";
        return getName().getString() + " [" + dim + "] — Locator Bar : " + loc
                + " | Émotion : " + emotion.name().toLowerCase(Locale.ROOT)
                + " | Long terme : " + butLongTerme.name().toLowerCase(Locale.ROOT)
                + " -> Moyen terme : " + etapeMoyenTerme.name().toLowerCase(Locale.ROOT)
                + " (" + actionCourtTerme + ", base=" + base + ", " + progressionBase + "/" + totalBlocsBase + ")";
    }

    // ---------- Émotions & préférences joueur ----------

    public void definirEmotion(Emotion nouvelle, float intensite) {
        emotion = nouvelle;
        intensiteEmotion = Mth.clamp(intensite, 0.1F, 1.0F);
        heureEmotion = System.currentTimeMillis();
    }

    private void actualiserEmotion() {
        long maintenant = System.currentTimeMillis();
        if (getHealth() <= 8.0F || combatActif) {
            definirEmotion(Emotion.INQUIETUDE, 0.85F);
            return;
        }
        if (etapeMoyenTerme == EtapeMoyenTerme.BASE_TERMINEE && maintenant - heureEmotion < 90_000L) {
            return;
        }
        if (ticksBloque >= 20) {
            definirEmotion(Emotion.FRUSTRATION, 0.65F);
            return;
        }
        ServerPlayer sp = joueurEnLignePrincipal();
        boolean loin = sp != null && (!level().dimension().equals(sp.level().dimension()) || distanceToSqr(sp) > 45 * 45);
        long silence = maintenant - Cerveau.derniereActivite();
        if (loin && silence > 75_000L) {
            definirEmotion(estFemme() ? Emotion.AFFECTION : Emotion.CURIOSITE, 0.72F);
        } else if (butLongTerme == ButLongTerme.CONSTRUIRE_BASE && etapeMoyenTerme != EtapeMoyenTerme.BASE_TERMINEE) {
            definirEmotion(Emotion.CONCENTRATION, 0.65F);
        } else if (silence > 120_000L) {
            definirEmotion(Emotion.ENNUI, 0.55F);
        } else if (maintenant - heureEmotion > 45_000L) {
            definirEmotion(Emotion.CURIOSITE, 0.5F);
        }
    }

    public void noterPreferenceJoueur(String texte) {
        if (texte == null || texte.isBlank()) return;
        String t = texte.toLowerCase(Locale.ROOT);
        if (!estFemme() && t.matches("(?s).*(maison|base|abri|construi|b[âa]ti|bois|arbre|b[ûu]che|pierre).*")) {
            baseAutorisee = true;
        }
        if (t.matches("(?s).*(sapin|[ée]pic[ée]a|spruce).*")) preferenceBois = "spruce";
        else if (t.matches("(?s).*(bouleau|birch).*")) preferenceBois = "birch";
        else if (t.matches("(?s).*(cerisier|cherry|rose).*")) preferenceBois = "cherry";
        else if (t.matches("(?s).*(sombre|dark\s*oak|noir).*")) preferenceBois = "dark_oak";
        else if (t.matches("(?s).*(acacia|orange).*")) preferenceBois = "acacia";
        else if (t.matches("(?s).*(jungle|tropical).*")) preferenceBois = "jungle";
        else if (t.matches("(?s).*(ch[êe]ne|oak).*")) preferenceBois = "oak";
        if (!preferenceBois.isEmpty()) {
            definirEmotion(Emotion.ENTHOUSIASME, 0.75F);
            questionsDejaPosees.add("bois_base");
        }
    }

    private ServerPlayer joueurEnLignePrincipal() {
        if (!(level() instanceof ServerLevel monde)) return null;
        if (demandeur != null) {
            ServerPlayer d = monde.getServer().getPlayerList().getPlayer(demandeur);
            if (d != null && d.isAlive()) return d;
        }
        List<ServerPlayer> joueurs = monde.getServer().getPlayerList().getPlayers();
        return joueurs.isEmpty() ? null : joueurs.get(0);
    }

    // ---------- Plan réel de la base 5x5 + craft + minage pierre ----------

    private record BlocPlan(BlockPos pos, Block type) {}

    private Block blocPlanchesPrefere() {
        return switch (preferenceBois) {
            case "spruce" -> Blocks.SPRUCE_PLANKS;
            case "birch" -> Blocks.BIRCH_PLANKS;
            case "cherry" -> Blocks.CHERRY_PLANKS;
            case "dark_oak" -> Blocks.DARK_OAK_PLANKS;
            case "acacia" -> Blocks.ACACIA_PLANKS;
            case "jungle" -> Blocks.JUNGLE_PLANKS;
            default -> Blocks.OAK_PLANKS;
        };
    }

    private Block blocBuchePrefere() {
        return switch (preferenceBois) {
            case "spruce" -> Blocks.SPRUCE_LOG;
            case "birch" -> Blocks.BIRCH_LOG;
            case "cherry" -> Blocks.CHERRY_LOG;
            case "dark_oak" -> Blocks.DARK_OAK_LOG;
            case "acacia" -> Blocks.ACACIA_LOG;
            case "jungle" -> Blocks.JUNGLE_LOG;
            default -> Blocks.OAK_LOG;
        };
    }

    private List<BlocPlan> genererPlanBase() {
        List<BlocPlan> plan = new ArrayList<>();
        if (baseCentre == null) return plan;
        Block planches = blocPlanchesPrefere();
        Block buche = blocBuchePrefere();
        // 1. Murs (5x5, porte ouverte à x=0, z=-2, y=0..1)
        for (int y = 0; y <= 2; y++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    boolean bord = Math.abs(dx) == 2 || Math.abs(dz) == 2;
                    if (!bord) continue;
                    boolean porte = (dx == 0 && dz == -2 && y <= 1);
                    if (porte) continue;
                    boolean coin = Math.abs(dx) == 2 && Math.abs(dz) == 2;
                    Block bloc = coin ? buche : (y == 0 ? Blocks.COBBLESTONE : planches);
                    plan.add(new BlocPlan(baseCentre.offset(dx, y, dz), bloc));
                }
            }
        }
        // 2. Établi intérieur
        plan.add(new BlocPlan(baseCentre.offset(-1, 0, -1), Blocks.CRAFTING_TABLE));
        // 3. Toit plat en planches (y=3)
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                plan.add(new BlocPlan(baseCentre.offset(dx, 3, dz), planches));
            }
        }
        return plan;
    }

    private boolean dejaConstruit(BlocPlan bp) {
        BlockState s = level().getBlockState(bp.pos);
        if (bp.type == Blocks.CRAFTING_TABLE) return s.is(Blocks.CRAFTING_TABLE);
        if (bp.type == Blocks.COBBLESTONE) return s.is(Blocks.COBBLESTONE) || s.is(Blocks.STONE);
        if (bp.type.defaultBlockState().is(BlockTags.LOGS)) return s.is(BlockTags.LOGS);
        if (bp.type.defaultBlockState().is(BlockTags.PLANKS)) return s.is(BlockTags.PLANKS);
        return s.is(bp.type);
    }

    private BlocPlan prochainBlocBase(boolean mursSeulement) {
        List<BlocPlan> plan = genererPlanBase();
        int faits = 0;
        BlocPlan suivant = null;
        for (BlocPlan bp : plan) {
            if (dejaConstruit(bp)) {
                faits++;
                continue;
            }
            if (suivant == null) {
                if (!mursSeulement || bp.pos.getY() < baseCentre.getY() + 3) {
                    suivant = bp;
                }
            }
        }
        progressionBase = faits;
        totalBlocsBase = Math.max(1, plan.size());
        return suivant;
    }

    private BlockPos trouverTerrainBasePlat() {
        BlockPos moi = blockPosition();
        BlockPos meilleur = null;
        int meilleurScore = Integer.MAX_VALUE;
        for (int r = 4; r <= 20; r += 2) {
            for (int dx = -r; dx <= r; dx += 2) {
                for (int dz = -r; dz <= r; dz += 2) {
                    BlockPos centre = moi.offset(dx, 0, dz);
                    int ySol = moi.getY();
                    for (int dy = 3; dy >= -3; dy--) {
                        BlockPos test = new BlockPos(centre.getX(), moi.getY() + dy, centre.getZ());
                        if (estTerreFerme(test)) {
                            ySol = test.getY();
                            break;
                        }
                    }
                    BlockPos c = new BlockPos(centre.getX(), ySol, centre.getZ());
                    if (!estTerreFerme(c) || estBiomeAquatique(c)) continue;
                    boolean eauProche = false;
                    int denivele = 0;
                    for (int ox = -2; ox <= 2; ox++) {
                        for (int oz = -2; oz <= 2; oz++) {
                            BlockPos s = c.offset(ox, -1, oz);
                            if (!level().getFluidState(s).isEmpty() || !level().getFluidState(s.above()).isEmpty()) {
                                eauProche = true;
                                break;
                            }
                            if (!level().getBlockState(s).blocksMotion()) denivele += 3;
                            if (level().getBlockState(s.above()).blocksMotion()) denivele += 2;
                        }
                        if (eauProche) break;
                    }
                    if (eauProche) continue;
                    int score = denivele * 10 + (int) Math.sqrt(c.distSqr(moi));
                    if (score < meilleurScore) {
                        Path chemin = getNavigation().createPath(c, 1);
                        if (chemin != null && chemin.canReach()) {
                            meilleurScore = score;
                            meilleur = c.immutable();
                        }
                    }
                }
            }
            if (meilleur != null) return meilleur;
        }
        return null;
    }

    private BlockPos chercherPierreNaturelle(int rayon) {
        BlockPos moi = blockPosition();
        List<BlockPos> candidats = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rayon, -8, -rayon), moi.offset(rayon, 5, rayon))) {
            if (estPositionBloquee(p)) continue;
            BlockState etat = level().getBlockState(p);
            if (!etat.is(BlockTags.BASE_STONE_OVERWORLD) && !etat.is(Blocks.COBBLESTONE)) continue;
            if (!level().getFluidState(p.above()).isEmpty()) continue;
            boolean expose = !level().getBlockState(p.above()).blocksMotion()
                    || !level().getBlockState(p.north()).blocksMotion()
                    || !level().getBlockState(p.south()).blocksMotion()
                    || !level().getBlockState(p.east()).blocksMotion()
                    || !level().getBlockState(p.west()).blocksMotion();
            if (!expose) continue;
            candidats.add(p.immutable());
        }
        candidats.sort(Comparator.comparingDouble(p -> p.distSqr(moi)));
        int essais = 0;
        for (BlockPos p : candidats) {
            if (essais++ >= 6) break;
            Path chemin = getNavigation().createPath(p, 1);
            if (chemin != null && chemin.canReach()) return p;
        }
        return null;
    }

    private int compterPierre() {
        return compterItemExact(sac, Items.COBBLESTONE)
                + compterItemExact(sac, Items.COBBLED_DEEPSLATE)
                + compterItemExact(sac, Items.STONE)
                + compterItemExact(sac, Items.ANDESITE)
                + compterItemExact(sac, Items.DIORITE)
                + compterItemExact(sac, Items.GRANITE);
    }

    private int compterItemExact(Container c, net.minecraft.world.item.Item item) {
        int total = 0;
        for (int i = 0; i < c.getContainerSize(); i++) {
            ItemStack s = c.getItem(i);
            if (!s.isEmpty() && s.is(item)) total += s.getCount();
        }
        return total;
    }

    private boolean aPioche() {
        return contient(sac, s -> s.is(ItemTags.PICKAXES));
    }

    private boolean effectuerCraftProgression() {
        boolean aFait = false;
        // 1. Convertit les bûches en planches si besoin
        while (compterItemTag(sac, ItemTags.PLANKS) < 16 && compterItemTag(sac, ItemTags.LOGS) > 4) {
            ItemStack b = prendre(sac, s -> s.is(ItemTags.LOGS), 1);
            if (b.isEmpty()) break;
            sac.addItem(planchesPourBuche(b));
            aFait = true;
        }
        // 2. Bâtons
        if (compterItemExact(sac, Items.STICK) < 4 && compterItemTag(sac, ItemTags.PLANKS) >= 2) {
            prendre(sac, s -> s.is(ItemTags.PLANKS), 2);
            sac.addItem(new ItemStack(Items.STICK, 4));
            aFait = true;
        }
        // 3. Établi
        if (compterItemExact(sac, Items.CRAFTING_TABLE) == 0 && compterItemTag(sac, ItemTags.PLANKS) >= 4
                && (baseCentre == null || !level().getBlockState(baseCentre.offset(-1, 0, -1)).is(Blocks.CRAFTING_TABLE))) {
            prendre(sac, s -> s.is(ItemTags.PLANKS), 4);
            sac.addItem(new ItemStack(Items.CRAFTING_TABLE, 1));
            aFait = true;
        }
        // 4. Pioche en pierre si disponible, sinon pioche en bois
        if (!aPioche() && compterPierre() >= 3 && compterItemExact(sac, Items.STICK) >= 2) {
            prendre(sac, s -> s.is(ItemTags.STONE_TOOL_MATERIALS) || s.is(Items.COBBLESTONE), 3);
            prendre(sac, s -> s.is(Items.STICK), 2);
            sac.addItem(new ItemStack(Items.STONE_PICKAXE, 1));
            aFait = true;
        } else if (!aPioche() && compterItemTag(sac, ItemTags.PLANKS) >= 3 && compterItemExact(sac, Items.STICK) >= 2) {
            prendre(sac, s -> s.is(ItemTags.PLANKS), 3);
            prendre(sac, s -> s.is(Items.STICK), 2);
            sac.addItem(new ItemStack(Items.WOODEN_PICKAXE, 1));
            aFait = true;
        }
        if (aFait) {
            swing(InteractionHand.MAIN_HAND);
            level().playSound(null, blockPosition(), SoundEvents.WOOD_PLACE, SoundSource.BLOCKS, 0.65F, 1.05F);
        }
        return aFait;
    }

    private boolean consommerBlocPourPlan(BlocPlan bp) {
        if (bp.type == Blocks.CRAFTING_TABLE) {
            return !prendre(sac, s -> s.is(Items.CRAFTING_TABLE), 1).isEmpty();
        }
        if (bp.type == Blocks.COBBLESTONE) {
            return !prendre(sac, s -> s.is(Items.COBBLESTONE) || s.is(Items.COBBLED_DEEPSLATE) || s.is(Items.STONE)
                    || s.is(Items.ANDESITE) || s.is(Items.DIORITE) || s.is(Items.GRANITE), 1).isEmpty();
        }
        if (bp.type.defaultBlockState().is(BlockTags.LOGS)) {
            return !prendre(sac, s -> s.is(ItemTags.LOGS), 1).isEmpty();
        }
        if (bp.type.defaultBlockState().is(BlockTags.PLANKS)) {
            return !prendre(sac, s -> s.is(ItemTags.PLANKS), 1).isEmpty();
        }
        return false;
    }

    private void notifierEtapeBase(String cle, String consigne) {
        if (!questionsDejaPosees.add(cle)) return;
        ServerPlayer sp = joueurEnLignePrincipal();
        if (sp == null) return;
        definirEmotion(Emotion.FIERTE, 0.85F);
        Cerveau.evenement(sp.server, sp, this, getName().getString() + " " + actionCourtTerme, consigne, true);
    }

    public String etat() {
        String arme = getMainHandItem().isEmpty() ? "mains nues" : getMainHandItem().getHoverName().getString();
        String action;
        if (proie != null) {
            action = "tu combats " + proie.getName().getString() + " (" + arme + ")";
        } else if (boisOrdreActif) {
            int nbBuches = compterItemTag(sac, ItemTags.LOGS);
            action = boisInfini
                    ? "tu coupes du bois en continu (" + nbBuches + " bûches dans ton inventaire)"
                    : "tu es en train de couper du bois (" + nbBuches + " bûches dans ton inventaire)";
        } else if (nourritureOrdreActif) {
            action = "tu cherches de la nourriture (sac, sol, baies/carottes/patates/melons ou chasse)";
        } else if (terreAMiner > 0) {
            action = terreInfinie
                    ? "tu mines de la terre en continu"
                    : "tu mines de la terre (" + (TERRE_VOULUE - terreAMiner) + "/" + TERRE_VOULUE + ")";
        } else if (explorerCible != null) {
            int dExp = (int) Math.round(Math.sqrt(explorerCible.distSqr(blockPosition())));
            action = "tu ouvres la voie en explorant devant le joueur (encore ~" + dExp + " blocs)";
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
        if (gesteExpressif != null && gesteExpressifTicks > 0) {
            action += " ; geste en cours : " + gesteExpressif.name().toLowerCase(Locale.ROOT);
        }
        if (resultat != null && System.currentTimeMillis() - heureResultat < 30_000L) {
            action += " ; " + resultat;
        }
        String pref = preferenceBois.isEmpty() ? "aucune préférence donnée" : preferenceBois;
        String biome = level().getBiome(blockPosition()).unwrapKey().map(k -> k.location().getPath()).orElse("inconnu");
        boolean eau = isInWater();
        String terrainInfo = eau
                ? "DANS L'EAU / EN TRAIN DE NAGER (tu n'es PAS sur la terre ferme !)"
                : "terrain sec";
        BlockPos arbreProche = chercherArbreRapide(28);
        String arbreInfo = arbreProche == null
                ? "AUCUN arbre visible à moins de 28 blocs"
                : "arbre réel à " + (int) Math.round(Math.sqrt(arbreProche.distSqr(blockPosition()))) + " blocs (" + directionVers(arbreProche) + ")";
        ServerPlayer spEtat = joueurEnLignePrincipal();
        String distJoueurInfo = "joueur non visible";
        if (spEtat != null && estVisibleLocatorBar(this, spEtat)) {
            int dj = (int) Math.round(distanceTo(spEtat));
            distJoueurInfo = dj + " blocs (" + directionCardinale(spEtat.getX() - getX(), spEtat.getZ() - getZ()) + ")";
        }
        String baseInfo = !baseAutorisee
                ? (estFemme() ? "aucune base demandée (tu restes près du joueur et lui offres des cadeaux)" : "pas encore commencée ni annoncée au joueur")
                : progressionBase + "/" + totalBlocsBase + " blocs (bois préféré : " + pref + ")";
        String cadeauxInfo = compterFleurs(cadeaux) > 0 || contient(cadeaux, NpcEntity::bonneNourriture)
                ? " ; cadeaux prêts pour lui : " + compterFleurs(cadeaux) + " fleur(s)"
                : "";
        return action
                + " ; terrain : " + terrainInfo
                + " ; biome : " + biome
                + " ; arbres : " + arbreInfo
                + " ; joueur : " + distJoueurInfo
                + " ; émotion actuelle : " + emotion.name().toLowerCase(Locale.ROOT) + " (" + Math.round(intensiteEmotion * 100) + "%)"
                + " ; objectif long terme : " + (baseAutorisee ? butLongTerme.name().toLowerCase(Locale.ROOT) : (estFemme() ? "rester près du joueur et lui faire plaisir avec des cadeaux" : "saluer et discuter avec le joueur"))
                + " ; étape moyen terme : " + (baseAutorisee ? etapeMoyenTerme.name().toLowerCase(Locale.ROOT) : (estFemme() ? "compagnie" : "accueil"))
                + " ; action court terme : " + actionCourtTerme
                + " ; base : " + baseInfo
                + cadeauxInfo
                + " ; dans ton sac : " + contenuSac();
    }

    private void envoyerCompteRendu() {
        ServerPlayer j = demandeur == null ? null : ((ServerLevel) level()).getServer().getPlayerList().getPlayer(demandeur);
        if (j != null) {
            // Une seule tentative : si le frein anti-monologue bloque, on garde l'info dans resultat sans empiler de spam.
            Cerveau.evenement(j.server, j, this, compteRendu, "Voici ce qui vient vraiment de se passer. " + resultat + ".", true);
        }
        compteRendu = null;
    }

    private void parlerSpontanement() {
        if (aSonPropreCerveau()) return;
        long maintenant = System.currentTimeMillis();
        if (maintenant < prochainBavardageAuto || compteRendu != null || combatActif
                || proie != null || !arriveeFaite || !accueilTermine || isInWater() || ecritureChatActive) {
            return;
        }
        ServerPlayer sp = joueurEnLignePrincipal();
        if (sp == null || sp.isSpectator()) return;

        String cle = null;
        String consigne = null;
        // 1. Vraie nécessité pour la base : demander le goût du joueur une seule fois (bois / style)
        if (baseAutorisee && butLongTerme == ButLongTerme.CONSTRUIRE_BASE
                && preferenceBois.isEmpty()
                && !questionsDejaPosees.contains("bois_base")
                && baseCentre != null
                && maintenant - Cerveau.derniereActivite() > 45_000L) {
            cle = "bois_base";
            consigne = "Tu construis une base pour " + sp.getGameProfile().getName()
                    + ". Pose une question courte et naturelle pour connaître son goût (ex : quel bois il préfère pour les murs/le toit).";
        }
        // 2. Initiative spontanée dès qu'il y a un vrai silence (peu importe l'émotion calme)
        else if (maintenant >= prochainQuestionnement
                && maintenant - Cerveau.derniereActivite() > 50_000L) {
            prochainQuestionnement = maintenant + 95_000L;
            long heureMonde = level().getDayTime() % 24000L;
            String meteo = level().isRaining() ? "il pleut" : ((heureMonde >= 12500L && heureMonde <= 23500L) ? "il fait nuit" : "le temps est clair");
            String etatJ = sp.getFoodData().getFoodLevel() <= 10 ? "tu remarques qu'il a peut-être faim"
                    : (sp.getHealth() < 12.0F ? "il semble blessé" : "vous avancez tranquillement");
            consigne = "Ça fait un petit moment que personne n'a parlé (" + meteo + ", " + etatJ + "). "
                    + "Tu peux réagir naturellement à ce qui t'entoure, à votre base ou aux ressources avec "
                    + sp.getGameProfile().getName() + " en 1 courte phrase.";
        } else {
            prochainBavardageAuto = maintenant + 20_000L;
            return;
        }

        if (Cerveau.evenement(sp.server, sp, this, null, consigne, true)) {
            if (cle != null) questionsDejaPosees.add(cle);
            prochainBavardageAuto = maintenant + 70_000L;
        } else {
            prochainBavardageAuto = maintenant + 25_000L;
        }
    }

    // ---------- Les caractères ----------

    boolean estFemme() { return perso.equals("femme"); }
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
        if (estFemme() || nourritureOrdreActif) {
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
        Vec3 oeilJ = j.getEyePosition();
        getLookControl().setLookAt(oeilJ.x, oeilJ.y, oeilJ.z, 26.0F, 22.0F);
        swing(InteractionHand.MAIN_HAND);
        demandeur = j.getUUID();
        terminer("tu viens de lui offrir " + quoi + " avec affection",
                "vient d'offrir " + quoi + " à " + j.getGameProfile().getName() + ".");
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
        if (getNavigation().isDone() || isCrouching() || ecritureChatActive || isInWater()
                || mode == Mode.SOCIAL || terreAMiner > 0 || gesteExpressif != null || objectif == Objectif.ANALYSER_ENVIRONS) {
            ticksBloque = 0;
            dernierePos = position();
            return;
        }
        double dist = position().distanceToSqr(dernierePos);
        dernierePos = position();
        if (dist < 0.09) {
            ticksBloque += 20;
            if (ticksBloque >= 60) {
                bloquerPositionCourante(30_000L);
                arreterMouvement();
                capExploration = (capExploration + 80.0F + random.nextFloat() * 40.0F) % 360.0F;
                objectif = Objectif.AUCUN;
                besoinScan = false;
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
        if (ecritureChatActive || proie != null || terreAMiner > 0 || boisOrdreActif || gesteExpressif != null || objectif == Objectif.ANALYSER_ENVIRONS || mode == Mode.SOCIAL) return;
        Path chemin = getNavigation().getPath();
        if (chemin == null || chemin.isDone()) return;

        // Si un joueur passe tout près devant elle, note ce qu'il fait et jette un bref coup d'œil
        long maintenant = System.currentTimeMillis();
        if (!aSonPropreCerveau() && guideCible == null && maintenant >= prochainCoupOeil) {
            Player proche = level().getNearestPlayer(this, 8.0);
            if (proche != null && !proche.isSpectator() && hasLineOfSight(proche)) {
                if (proche.swinging) {
                    observationJoueur = "le joueur est en train de creuser/frapper juste à côté";
                    heureObservation = maintenant;
                } else if (distanceToSqr(proche) < 36.0) {
                    observationJoueur = "le joueur est tout près de toi";
                    heureObservation = maintenant;
                }
                Vec3 oeilProche = proche.getEyePosition();
                getLookControl().setLookAt(oeilProche.x, oeilProche.y, oeilProche.z, 22.0F, 20.0F);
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
        if (ecritureChatActive || proie != null || terreAMiner > 0 || boisOrdreActif || gesteExpressif != null || combatActif || guideCible != null) return;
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

        // Un suivi lancé par le chat (non forcé par /pnj suivre) expire automatiquement après 55 s
        if (suit != null && !suitParCommande && finSuivre > 0L && System.currentTimeMillis() >= finSuivre) {
            suit = null;
            finSuivre = 0L;
        }

        // « Rester » se termine tout seul quand le joueur s'éloigne (plus de 16 blocs)
        if (reste) {
            if (level().getNearestPlayer(this, 16.0) != null) {
                resteJoueurVu = true;
            } else if (resteJoueurVu) {
                reste = false;
                resteJoueurVu = false;
            }
        }

        // PRIORITÉ ABSOLUE : gel total tant que Cerveau affiche "est en train d'écrire..."
        if (enTrainDEcrire()) {
            appliquerGelEcriture();
            return;
        }
        // Garde-fou : impossible de rester figée en mode SOCIAL après un message, une erreur ou un geste
        if (enAttenteReponse && System.currentTimeMillis() - debutAttenteReponse > 4_000L) {
            enAttenteReponse = false;
            if (mode == Mode.SOCIAL) changerMode(Mode.OBJECTIF);
        }
        if (mode == Mode.SOCIAL && !ecritureChatActive && !enAttenteReponse && gesteExpressif == null) {
            changerMode(Mode.OBJECTIF);
        }
        if (!isInWater() && rejoindreJoueur == null && getPathfindingMalus(PathType.WATER) >= 0.0F) {
            setPathfindingMalus(PathType.WATER, -1.0F);
        }
        if (!estFemme() && accueilTermine && !baseAutorisee && !isInWater() && heureFinAccueil > 0
                && System.currentTimeMillis() - heureFinAccueil > 90_000L) {
            baseAutorisee = true;
        }
        if (estFemme() && mode == Mode.ENNUI) {
            changerMode(Mode.OBJECTIF);
        }
        // Regard parallèle naturel vers le joueur quand elle est calme tout près de lui
        if (!estFemme() && baseAutorisee && !ecritureChatActive && !combatActif && !isInWater() && tickCount % 25 == 0 && getNavigation().isDone()) {
            Player jProche = level().getNearestPlayer(this, 10.0);
            if (jProche != null && !jProche.isSpectator() && hasLineOfSight(jProche)) {
                Vec3 oeil = jProche.getEyePosition();
                getLookControl().setLookAt(oeil.x, oeil.y, oeil.z, 20.0F, 18.0F);
            }
        }
        if (snackTicks > 0 && --snackTicks == 0) {
            stopUsingItem();
            if (!combatActif && !torcheSortie) setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
        }
        if (tickCount % 5 == 0) ramasser();
        if (tickCount % 4 == 0) {
            gererPortillons();
            regardNaturelEnMarchant();
            if (!aSonPropreCerveau()) multitacheFoliageEnMarchant();
        }
        if (tickCount % 10 == 0) enregistrerSecteurActuel();
        if (tickCount % 100 == 0) scannerReperesReels();
        if (tickCount % 20 == 0) {
            maintenirChunksCharges();
            actualiserEmotion();
            gererTorche();
            antiBlocage();
            if (estFemme()) {
                esprit.battement();
            }
            else if (estSukuna()) vieDeSukuna();
            if (!aSonPropreCerveau()) vieSocialeDeJoueur();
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
        tag.putBoolean("AccueilTermine", accueilTermine);
        tag.putBoolean("BaseAutorisee", baseAutorisee);
        tag.putString("ButLong", butLongTerme.name());
        tag.putString("EtapeMoyen", etapeMoyenTerme.name());
        tag.putString("PrefBois", preferenceBois);
        tag.putString("Emotion", emotion.name());
        tag.putFloat("EmotionInt", intensiteEmotion);
        tag.putString("QuestionsPosees", String.join(",", questionsDejaPosees));
        if (baseCentre != null) tag.putLong("BaseCentre", baseCentre.asLong());
        if (suit != null) {
            tag.putUUID("Suit", suit);
            tag.putBoolean("SuitParCommande", suitParCommande);
        }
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
        accueilTermine = tag.contains("AccueilTermine") ? tag.getBoolean("AccueilTermine") : true;
        baseAutorisee = tag.getBoolean("BaseAutorisee");
        suit = tag.hasUUID("Suit") ? tag.getUUID("Suit") : null;
        suitParCommande = suit != null && tag.contains("SuitParCommande") && tag.getBoolean("SuitParCommande");
        finSuivre = (suit != null && !suitParCommande) ? System.currentTimeMillis() + 55_000L : 0L;
        cadeaux.fromTag(tag.getList("Cadeaux", 10), level().registryAccess());
        faveurs = tag.getInt("Faveurs");
        if (tag.contains("ButLong")) {
            try { butLongTerme = ButLongTerme.valueOf(tag.getString("ButLong")); } catch (IllegalArgumentException ignored) {}
        }
        if (tag.contains("EtapeMoyen")) {
            try { etapeMoyenTerme = EtapeMoyenTerme.valueOf(tag.getString("EtapeMoyen")); } catch (IllegalArgumentException ignored) {}
        }
        if (tag.contains("PrefBois")) preferenceBois = tag.getString("PrefBois");
        if (tag.contains("Emotion")) {
            try { emotion = Emotion.valueOf(tag.getString("Emotion")); } catch (IllegalArgumentException ignored) {}
        }
        if (tag.contains("EmotionInt")) intensiteEmotion = tag.getFloat("EmotionInt");
        if (tag.contains("BaseCentre")) baseCentre = BlockPos.of(tag.getLong("BaseCentre"));
        if (tag.contains("QuestionsPosees")) {
            questionsDejaPosees.clear();
            for (String q : tag.getString("QuestionsPosees").split(",")) {
                if (!q.isBlank()) questionsDejaPosees.add(q.trim());
            }
        }
        synchroniserVitesseJoueur();
        doitAccueillir = false;
        arriveeFaite = true;
        if (estSukuna()) { suit = null; reste = false; }
    }

    // ---------- Accès pour VieLibre ----------

    boolean libreDeVivre(ServerPlayer sp) {
        // Une tâche promise ou un ordre passe toujours avant ; les anciens automatismes (cadeaux, base)
        // sont coupés pour Femme, donc ils ne doivent plus la laisser plantée là.
        return estFemme() && arriveeFaite && !ecritureChatActive && !enAttenteReponse
                && !reste && suit == null && guideCible == null && rejoindreJoueur == null && explorerCible == null
                && proie == null && terreAMiner == 0 && !boisOrdreActif && !nourritureOrdreActif
                && gesteExpressif == null && !combatActif && !isInWater()
                && esprit != null && !esprit.aUneTache();
    }

    Emotion humeur() { return emotion; }

    void noterActivite(String quoi) {
        activiteActuelle = quoi;
        actionCourtTerme = quoi;
    }

    boolean marcherVers(BlockPos p, double vitesse, int distanceArret) {
        return allerVers(p.getX() + 0.5, p.getY(), p.getZ() + 0.5, vitesse, distanceArret);
    }

    boolean solSur(BlockPos p) { return estTerreFerme(p); }

    BlockPos fleurProche(int rayon) {
        return compterFleurs(cadeaux) >= 2 ? null : chercherFleurAccessible(rayon);
    }

    BlockPos riveProche(int rayon) { return chercherBordDeLac(rayon); }

    void cueillir(BlockPos p) { casserInstantaneEnMarchant(p, true); }

    // ---------- Accès pour Esprit ----------

    /** Femme est pilotée par un seul cerveau (Esprit) au lieu du chat + automatismes. */
    boolean aSonPropreCerveau() { return estFemme(); }

    /** Le corps est pris par une tâche ou un danger. */
    boolean corpsOccupe() {
        return capaciteActive() || boisOrdreActif || terreAMiner > 0 || nourritureOrdreActif || explorerCible != null
                || rejoindreJoueur != null || proie != null || guideCible != null || combatActif || isInWater();
    }

    boolean rejointDeja() { return rejoindreJoueur != null; }

    boolean veutRester() {
        return !capaciteActive() && esprit != null && esprit.auRepos() && suit == null && rejoindreJoueur == null && explorerCible == null
                && proie == null && !boisOrdreActif && terreAMiner == 0 && !isInWater();
    }

    ServerPlayer joueurProche() { return esprit == null ? null : esprit.joueurProche(); }

    boolean enConversation() { return esprit != null && esprit.enConversation(); }

    boolean accompagne() { return suit != null; }

    /** Marcher avec lui parce qu'elle en a envie, pour un temps limité. */
    void suivrePendant(UUID joueur, long ms) {
        suivre(joueur, false);
        finSuivre = System.currentTimeMillis() + ms;
    }

    int compter(Predicate<ItemStack> voulu) {
        int total = 0;
        for (SimpleContainer c : poches()) {
            for (int i = 0; i < c.getContainerSize(); i++) {
                if (!c.getItem(i).isEmpty() && voulu.test(c.getItem(i))) total += c.getItem(i).getCount();
            }
        }
        return total;
    }

    /** Met directement dans l'inventaire du joueur (ou à ses pieds s'il est plein). */
    int donnerA(ServerPlayer j, Predicate<ItemStack> voulu, int combien) {
        int reste = combien;
        for (SimpleContainer c : poches()) {
            ItemStack pile;
            while (reste > 0 && !(pile = prendre(c, voulu, reste)).isEmpty()) {
                reste -= pile.getCount();
                j.getInventory().add(pile);
                if (!pile.isEmpty()) j.drop(pile, false);
            }
        }
        arreterMouvement();
        getLookControl().setLookAt(j.getEyePosition());
        swing(InteractionHand.MAIN_HAND);
        return combien - reste;
    }

    String butsActifs() {
        return goalSelector.getAvailableGoals().stream().filter(net.minecraft.world.entity.ai.goal.WrappedGoal::isRunning)
                .map(g -> g.getGoal().getClass().getSimpleName()).collect(java.util.stream.Collectors.joining(","));
    }

    boolean capaciteActive() {
        return (tourner != null && tourner.actif()) || (prospecter != null && prospecter.actif());
    }

    boolean disponible() {
        return !capaciteActive() && estFemme() && arriveeFaite && !ecritureChatActive && !reste && suit == null && guideCible == null
                && explorerCible == null && rejoindreJoueur == null && proie == null && terreAMiner == 0 && !boisOrdreActif
                && !nourritureOrdreActif && !combatActif && !isInWater();
    }

    List<SimpleContainer> poches() { return List.of(sac, cadeaux); }

    String inventaire() {
        java.util.Map<String, Integer> total = new java.util.TreeMap<>();
        for (SimpleContainer c : poches()) {
            for (int i = 0; i < c.getContainerSize(); i++) {
                ItemStack s = c.getItem(i);
                if (!s.isEmpty()) total.merge(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(s.getItem()).toString(),
                        s.getCount(), Integer::sum);
            }
        }
        return total.isEmpty() ? "rien" : total.toString();
    }

    ItemStack outil(BlockState etat) { return choisirOutilReelPour(etat); }

    void frapper(Mob cible) { frapperCommeJoueur(cible, false); }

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
        @Override public boolean canContinueToUse() { return guideCible != null && !ecritureChatActive && duree < 1800; }

        @Override
        public void start() {
            recalcul = 0;
            duree = 0;
            setSprinting(false);
        }

        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void tick() {
            BlockPos cible = guideCible;
            if (cible == null || ecritureChatActive || duree >= 1800) {
                arreterMouvement();
                return;
            }
            duree++;
            Player j = guideJoueur == null ? null : level().getPlayerByUUID(guideJoueur);
            double distCible = distanceToSqr(Vec3.atCenterOf(cible));
            if (distCible <= 16.0) {
                arreterMouvement();
                getLookControl().setLookAt(cible.getX() + 0.5, cible.getY() + 0.5, cible.getZ() + 0.5);
                if (j != null) {
                    String nomLieu = (guideNom == null || guideNom.isBlank()) ? "ce lieu" : guideNom;
                    demandeur = j.getUUID();
                    terminer("tu viens d'arriver devant " + nomLieu + " avec le joueur", "est arrivée devant " + nomLieu + ".");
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
                getNavigation().moveTo(cible.getX() + 0.5, cible.getY(), cible.getZ() + 0.5, 1.0);
            }
        }

        @Override
        public void stop() {
            if (duree >= 1800) guideCible = null;
            arreterMouvement();
        }
    }

    /** Revient vers le joueur (nage ou marche) sur [VIENS] ou rappel, puis s'arrête sans laisse permanente. */
    private class RejoindreJoueurGoal extends Goal {
        private int recalcul;
        private int sansProgres;
        private int detours;
        private int detourTicks;
        private double meilleure;

        RejoindreJoueurGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }
        @Override public boolean canUse() { return rejoindreJoueur != null && !ecritureChatActive && proie == null; }
        @Override public boolean canContinueToUse() { return canUse(); }
        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void start() {
            recalcul = 0;
            sansProgres = 0;
            detours = 0;
            detourTicks = 0;
            meilleure = Double.MAX_VALUE;
            // Cherche des chemins bien plus longs (collines, contournements), eau permise si nécessaire
            getNavigation().setMaxVisitedNodesMultiplier(4.0F);
            setPathfindingMalus(PathType.WATER, 4.0F);
        }

        @Override
        public void tick() {
            UUID cibleId = rejoindreJoueur;
            if (cibleId == null) return;
            ServerPlayer j = ((ServerLevel) level()).getServer().getPlayerList().getPlayer(cibleId);
            if (j == null || !j.isAlive() || j.level() != level()) {
                rejoindreJoueur = null;
                return;
            }
            double dist = distanceTo(j);
            Vec3 oeil = j.getEyePosition();
            if (dist <= 3.5 && Math.abs(j.getY() - getY()) < 3.0) {
                rejoindreJoueur = null;
                arreterMouvement();
                getLookControl().setLookAt(oeil.x, oeil.y, oeil.z, 26.0F, 22.0F);
                noterActivite("est arrivée près de " + j.getGameProfile().getName());
                NpcLlama.LOG.info("[rejoindre] arrivée");
                return;
            }
            if (--rejoindreTicks <= 0) {
                renoncer(j);
                return;
            }
            if (dist < meilleure - 1.0) {
                meilleure = dist;
                sansProgres = 0;
            } else if (++sansProgres >= 100) { // 5 s sans se rapprocher
                sansProgres = 0;
                if (++detours > 4 || !detour(j)) {
                    renoncer(j);
                    return;
                }
                detourTicks = 80;
            }
            setSprinting(dist > 8.0 && !isInWater());
            if (detourTicks > 0) {
                detourTicks--;
                if (getNavigation().isDone()) detourTicks = 0;
                return;
            }
            if (--recalcul <= 0 || getNavigation().isDone()) {
                recalcul = 12;
                if (!getNavigation().moveTo(j, 1.0)) sansProgres += 40;
            }
            getLookControl().setLookAt(oeil.x, oeil.y, oeil.z, 22.0F, 18.0F);
        }

        /** Pas de chemin direct : passe par le point atteignable qui la rapproche le plus. */
        private boolean detour(ServerPlayer j) {
            double cap = Math.atan2(j.getZ() - getZ(), j.getX() - getX());
            Path meilleurChemin = null;
            double meilleurScore = Double.MAX_VALUE;
            for (double a : new double[]{0.0, 0.7, -0.7, 1.4, -1.4, 2.2, -2.2}) {
                double pas = 8 + random.nextInt(9);
                BlockPos vise = BlockPos.containing(getX() + Math.cos(cap + a) * pas, getY(), getZ() + Math.sin(cap + a) * pas);
                BlockPos p = level().getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, vise);
                Path chemin = getNavigation().createPath(p, 1);
                if (chemin == null || !chemin.canReach()) continue;
                double score = p.distSqr(j.blockPosition()) + detours * random.nextInt(60);
                if (score < meilleurScore) {
                    meilleurScore = score;
                    meilleurChemin = chemin;
                }
            }
            return meilleurChemin != null && getNavigation().moveTo(meilleurChemin, 1.0);
        }

        private void renoncer(ServerPlayer j) {
            rejoindreJoueur = null;
            arreterMouvement();
            int d = (int) Math.round(distanceTo(j));
            int h = (int) Math.round(j.getY() - getY());
            NpcLlama.LOG.info("[rejoindre] abandon : à {} blocs, dénivelé {}", d, h);
            if (esprit != null) esprit.vivre("Tu n'as pas trouvé de passage pour aller vers lui (à " + d + " blocs).", 4);
        }

        @Override
        public void stop() {
            // La demande reste en mémoire : interrompue (eau, creeper), elle reprendra ensuite
            getNavigation().setMaxVisitedNodesMultiplier(1.0F);
            if (!isInWater()) setPathfindingMalus(PathType.WATER, -1.0F);
            setSprinting(false);
            arreterMouvement();
        }
    }

    /** Explore résolument vers l'avant sans jamais rester figée indéfiniment (ni en tâche autonome, ni si le joueur est loin). */
    private class ExplorerGoal extends Goal {
        private int maxTicks() { return explorerPourTache ? 400 : 800; }

        ExplorerGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }
        @Override public boolean canUse() { return explorerCible != null && !ecritureChatActive && proie == null; }
        @Override public boolean canContinueToUse() { return explorerCible != null && !ecritureChatActive && proie == null && explorerDuree < maxTicks(); }
        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void start() {
            explorerRecalcul = 0;
            explorerImmobileTicks = 0;
            explorerDernierePos = blockPosition().immutable();
            setPose(Pose.STANDING);
        }

        private void terminerExploration() {
            explorerCible = null;
            explorerJoueur = null;
            explorerPourTache = false;
            explorerImmobileTicks = 0;
            explorerDernierePos = null;
            setSprinting(false);
            arreterMouvement();
        }

        @Override
        public void tick() {
            BlockPos cible = explorerCible;
            if (cible == null || ecritureChatActive || proie != null || explorerDuree >= maxTicks()) {
                terminerExploration();
                return;
            }
            explorerDuree++;
            Player j = explorerJoueur == null ? null : level().getPlayerByUUID(explorerJoueur);
            // Zéro laisse en exploration : rien dans le code ne la force à s'arrêter pour attendre le joueur.
            // Détection de blocage : si elle ne progresse plus pendant 4 s, tente un détour ; après 8 s, libère le corps.
            BlockPos maintenantPos = blockPosition();
            if (explorerDernierePos == null || maintenantPos.distSqr(explorerDernierePos) >= 4.0) {
                explorerDernierePos = maintenantPos.immutable();
                explorerImmobileTicks = 0;
            } else {
                explorerImmobileTicks++;
                if (explorerImmobileTicks == 80) {
                    BlockPos detour = choisirEtapeExploration(-explorerDirZ, explorerDirX, explorerPourTache ? 18 : 22);
                    if (detour != null && !detour.equals(cible)) {
                        explorerCible = detour;
                        explorerRecalcul = 0;
                        cible = detour;
                    }
                } else if (explorerImmobileTicks >= 160) {
                    terminerExploration();
                    noter("tu n'as pas réussi à contourner l'obstacle en explorant");
                    return;
                }
            }
            double distCibleSqr = distanceToSqr(Vec3.atCenterOf(cible));
            if (distCibleSqr <= 20.25) {
                if (--explorerEtapes > 0) {
                    BlockPos prochaine = choisirEtapeExploration(explorerDirX, explorerDirZ, 28);
                    explorerCible = prochaine;
                    explorerRecalcul = 0;
                    if (prochaine != null) {
                        int d = (int) Math.round(Math.sqrt(prochaine.distSqr(blockPosition())));
                        activiteActuelle = "continue d'ouvrir la voie (" + d + " blocs)";
                    }
                    return;
                }
                int parcouru = explorerDepart == null ? 0 : (int) Math.round(Math.sqrt(blockPosition().distSqr(explorerDepart)));
                boolean etaitPourTache = explorerPourTache;
                terminerExploration();
                if (!etaitPourTache && j != null) {
                    demandeur = j.getUUID();
                    terminer("tu as avancé d'environ " + parcouru + " blocs vers l'avant pour ouvrir la voie",
                            "a avancé de " + parcouru + " blocs en explorant.");
                }
                return;
            }
            setSprinting(distCibleSqr > 100.0 && !isInWater());
            if (--explorerRecalcul <= 0) {
                explorerRecalcul = 14;
                if (!getNavigation().moveTo(cible.getX() + 0.5, cible.getY(), cible.getZ() + 0.5, 1.0)) {
                    BlockPos detour = choisirEtapeExploration(-explorerDirZ, explorerDirX, explorerPourTache ? 18 : 22);
                    if (detour != null && !detour.equals(cible)) {
                        explorerCible = detour;
                    }
                }
            }
        }

        @Override
        public void stop() {
            terminerExploration();
        }
    }

    /** Bref contact visuel à l'apparition (0 sneak, 0 saut), puis passe aussitôt à un vrai objectif. */
    private void preparerCoupsOeil(float refYaw) {
        baseYawScan = refYaw;
        float sens = random.nextBoolean() ? 1.0F : -1.0F;
        angleCoupOeil1 = refYaw + sens * (38.0F + random.nextFloat() * 34.0F);
        angleCoupOeil2 = refYaw - sens * (34.0F + random.nextFloat() * 44.0F);
        pitchCoupOeil1 = (random.nextFloat() - 0.35F) * 0.65F;
        pitchCoupOeil2 = (random.nextFloat() - 0.45F) * 0.65F;
        dureeCoupOeil1 = 9 + random.nextInt(6);
        dureeRegardTotal = dureeCoupOeil1 + 10 + random.nextInt(6);
    }

    private class ArriveeJoueurGoal extends Goal {
        private Player joueur;
        private int ticks;

        ArriveeJoueurGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }

        @Override
        public boolean canUse() {
            if (aSonPropreCerveau() || !doitAccueillir || arriveeFaite || ecritureChatActive) return false;
            joueur = level().getNearestPlayer(NpcEntity.this, 24);
            return joueur != null;
        }

        @Override
        public boolean canContinueToUse() {
            return !ecritureChatActive && !boisOrdreActif && terreAMiner <= 0 && joueur != null && joueur.isAlive() && ticks < 46;
        }

        @Override
        public void start() {
            ticks = 0;
            float yawJoueur = joueur != null
                    ? (float) (Mth.atan2(joueur.getZ() - getZ(), joueur.getX() - getX()) * (180.0 / Math.PI)) - 90.0F
                    : getYRot();
            preparerCoupsOeil(yawJoueur);
            arreterMouvement();
            activiteActuelle = "découvre les environs";
        }

        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void tick() {
            if (joueur == null || !joueur.isAlive() || ecritureChatActive) {
                arreterMouvement();
                return;
            }
            ticks++;
            arreterMouvement();
            // Deux brefs coups d'œil asymétriques (comme un joueur qui découvre la map), puis vers le joueur
            if (ticks <= dureeCoupOeil1) {
                float rad = angleCoupOeil1 * Mth.DEG_TO_RAD;
                getLookControl().setLookAt(getX() - Mth.sin(rad) * 7.0, getEyeY() + pitchCoupOeil1, getZ() + Mth.cos(rad) * 7.0, 24.0F, 18.0F);
            } else if (ticks <= dureeRegardTotal) {
                float rad = angleCoupOeil2 * Mth.DEG_TO_RAD;
                getLookControl().setLookAt(getX() - Mth.sin(rad) * 7.0, getEyeY() + pitchCoupOeil2, getZ() + Mth.cos(rad) * 7.0, 22.0F, 18.0F);
            } else {
                Vec3 oeil = joueur.getEyePosition();
                getLookControl().setLookAt(oeil.x, oeil.y, oeil.z, 24.0F, 20.0F);
            }
        }

        @Override
        public void stop() {
            Player jMem = joueur;
            besoinScan = false;
            arreterMouvement();
            doitAccueillir = false;
            arriveeFaite = true;
            joueur = null;
            changerMode(Mode.OBJECTIF);
            objectif = Objectif.AUCUN;
            // Réaction spontanée occasionnelle (jamais forcée à chaque spawn)
            if (jMem instanceof ServerPlayer sp && !ecritureChatActive && !boisOrdreActif && terreAMiner <= 0 && random.nextDouble() < 0.35) {
                lancerGesteExpressif(random.nextBoolean() ? Geste.SAUTILLER : Geste.SALUER, sp, 34);
            }
        }
    }

    private class SortirDeLeauGoal extends Goal {
        private BlockPos berge;
        private int duree;
        private int recalcul;

        SortirDeLeauGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }
        @Override public boolean canUse() { return isInWater() && proie == null && ticksDansEau >= 6; }
        @Override public boolean canContinueToUse() { return isInWater() && proie == null && duree < 180; }

        @Override
        public void start() {
            duree = 0; recalcul = 0;
            setPathfindingMalus(PathType.WATER, 4.0F);
            Player proche = level().getNearestPlayer(NpcEntity.this, 48);
            if (proche != null && !proche.isInWater() && estTerreFerme(proche.blockPosition())) {
                berge = proche.blockPosition().immutable();
            } else {
                berge = trouverBergeAtteignable();
            }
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

        @Override public void stop() {
            setPathfindingMalus(PathType.WATER, -1.0F);
            berge = null;
            arreterMouvement();
        }
    }

    /** Mode SOCIAL : attend calmement la réponse du joueur (0 sneak gratuit, 0 saut gratuit). */
    private class SocialAttenteGoal extends Goal {
        private Player joueur;

        SocialAttenteGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }

        @Override
        public boolean canUse() {
            if (ecritureChatActive || aSonPropreCerveau()) return false;
            if (!enAttenteReponse) {
                if (mode == Mode.SOCIAL && gesteExpressif == null) changerMode(Mode.OBJECTIF);
                return false;
            }
            if (reste || suit != null || guideCible != null || proie != null
                    || terreAMiner > 0 || boisOrdreActif || gesteExpressif != null) {
                enAttenteReponse = false;
                if (mode == Mode.SOCIAL) changerMode(Mode.OBJECTIF);
                return false;
            }
            if (System.currentTimeMillis() - debutAttenteReponse > 3_500L) {
                enAttenteReponse = false;
                changerMode(Mode.OBJECTIF);
                return false;
            }
            joueur = level().getNearestPlayer(NpcEntity.this, 20);
            if (joueur == null || !joueur.isAlive()) {
                enAttenteReponse = false;
                changerMode(Mode.OBJECTIF);
                return false;
            }
            return true;
        }

        @Override
        public boolean canContinueToUse() {
            if (ecritureChatActive) return false;
            if (!enAttenteReponse || reste || suit != null || guideCible != null
                    || proie != null || terreAMiner > 0 || boisOrdreActif || gesteExpressif != null) {
                enAttenteReponse = false;
                if (mode == Mode.SOCIAL) changerMode(Mode.OBJECTIF);
                return false;
            }
            if (System.currentTimeMillis() - debutAttenteReponse > 3_500L) {
                enAttenteReponse = false;
                changerMode(Mode.OBJECTIF);
                return false;
            }
            return joueur != null && joueur.isAlive();
        }

        @Override
        public void start() {
            setPose(Pose.STANDING);
            activiteActuelle = "attend la réponse du joueur";
        }

        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void tick() {
            if (joueur == null || !joueur.isAlive() || ecritureChatActive) {
                arreterMouvement();
                return;
            }
            setPose(Pose.STANDING);
            Vec3 oeil = joueur.getEyePosition();
            getLookControl().setLookAt(oeil.x, oeil.y, oeil.z, 22.0F, 18.0F);
            // Multitâche naturel : si le joueur s'éloigne en parlant, elle le suit doucement au lieu de rester figée
            if (distanceToSqr(joueur) > 36.0 && !isInWater()) {
                if (tickCount % 10 == 0) getNavigation().moveTo(joueur, 1.0);
            } else {
                arreterMouvement();
            }
        }

        @Override public void stop() { setPose(Pose.STANDING); arreterMouvement(); }
    }

    /** Mode OBJECTIF : bois -> craft planches, exploration réelle par secteurs inédits, fleurs -> cadeau. */
    private class ObjectifGoal extends Goal {
        private BlockPos blocCible;
        private BlocPlan blocPlanCible;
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
            if (aSonPropreCerveau()) return false;
            if (mode != Mode.OBJECTIF || ecritureChatActive || enAttenteReponse || reste || suit != null
                    || guideCible != null || proie != null || terreAMiner > 0 || boisOrdreActif || gesteExpressif != null || --pauseCourte > 0) return false;
            return choisirObjectif();
        }

        private boolean choisirObjectif() {
            blocCible = null; blocPlanCible = null; destExplore = null; destinataire = null;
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

            // 3. Ne jamais chercher du bois/bâtir en nageant ni fuir le joueur avant l'accueil
            if (isInWater()) return false;
            if (!accueilTermine || (!baseAutorisee && !estFemme())) {
                actionCourtTerme = !accueilTermine ? "attend de saluer le joueur" : "reste près du joueur";
                activiteActuelle = actionCourtTerme;
                if (j instanceof ServerPlayer sp && !sp.isSpectator() && !sp.isInWater()
                        && distanceToSqr(sp) > 49.0 && estTerreFerme(sp.blockPosition())) {
                    if (allerVers(sp.getX(), sp.getY(), sp.getZ(), 1.0, 2)) {
                        objectif = Objectif.EXPLORER;
                        destExplore = sp.position();
                        return true;
                    }
                }
                pauseCourte = 8;
                return false;
            }
            // Personnalité de Femme : reste naturellement près du joueur et lui rapporte de vrais cadeaux (fleurs/nourriture)
            if (estFemme() && !baseAutorisee) {
                if (j instanceof ServerPlayer sp && !sp.isSpectator()) {
                    double distJ = distanceToSqr(sp);
                    // Si le joueur s'éloigne à plus de 8 blocs, elle le rattrape naturellement (sans errer loin de lui)
                    if (distJ > 64.0 && !sp.isInWater() && estTerreFerme(sp.blockPosition())) {
                        actionCourtTerme = "rejoint " + sp.getGameProfile().getName() + " pour rester près de lui";
                        activiteActuelle = actionCourtTerme;
                        if (allerVers(sp.getX(), sp.getY(), sp.getZ(), 1.0, 2)) {
                            objectif = Objectif.EXPLORER;
                            destExplore = sp.position();
                            return true;
                        }
                    }
                    // Cueille UNE vraie fleur à proximité (sans jamais tondre l'herbe) pour lui offrir
                    if (compterFleurs(cadeaux) == 0 && maintenant >= prochaineFleur - 15_000L && distJ <= 225.0) {
                        BlockPos fleur = chercherFleurAccessible(14);
                        if (fleur != null && fleur.distSqr(sp.blockPosition()) <= 18 * 18
                                && allerVers(fleur.getX() + 0.5, fleur.getY(), fleur.getZ() + 0.5, 1.0, 0)) {
                            derniereFleurVue = fleur;
                            actionCourtTerme = "cueille une fleur pour " + sp.getGameProfile().getName();
                            activiteActuelle = actionCourtTerme;
                            intention = "t'offrir une fleur trouvée tout près";
                            objectif = Objectif.CUEILLIR_FLEURS;
                            blocCible = fleur;
                            return true;
                        }
                    }
                    // Sinon reste calmement tout près du joueur sans jamais se promener sans raison ni frapper le gazon
                    actionCourtTerme = "reste près de " + sp.getGameProfile().getName();
                    activiteActuelle = actionCourtTerme;
                    pauseCourte = 10;
                    return false;
                }
                actionCourtTerme = "attend " + (j != null ? j.getName().getString() : "le joueur");
                activiteActuelle = actionCourtTerme;
                pauseCourte = 14;
                return false;
            }
            besoinScan = false;
            if (butLongTerme == ButLongTerme.CONSTRUIRE_BASE) {
                // 3a. Choix d'un vrai terrain sec et plat (sinon marche immédiatement vers un autre secteur sec)
                if (baseCentre == null) {
                    etapeMoyenTerme = EtapeMoyenTerme.CHOISIR_EMPLACEMENT;
                    actionCourtTerme = "cherche un terrain plat et sec pour la base";
                    if (maintenant >= prochaineRechercheTerrain) {
                        BlockPos site = trouverTerrainBasePlat();
                        if (site != null) {
                            baseCentre = site;
                            etapeMoyenTerme = EtapeMoyenTerme.PREPARER_TERRAIN;
                            notifierEtapeBase("base_emplacement",
                                    "Tu viens de repérer un bon coin plat pour commencer à bâtir une base pour le joueur. Dis-le en 1 phrase courte si pertinent.");
                        } else {
                            prochaineRechercheTerrain = maintenant + 4_500L;
                        }
                    }
                    if (baseCentre == null) {
                        Vec3 dest = choisirCapInedit();
                        if (dest != null && allerVers(dest.x, dest.y, dest.z, 1.0, 0)) {
                            objectif = Objectif.EXPLORER; destExplore = dest;
                            activiteActuelle = actionCourtTerme;
                            return true;
                        }
                    }
                }
                // 3b. Passe directement au bois (zéro tonte inutile d'herbe ; chaque bloc remplacera sa case à la pose)
                if (baseCentre != null && etapeMoyenTerme == EtapeMoyenTerme.PREPARER_TERRAIN) {
                    etapeMoyenTerme = EtapeMoyenTerme.COLLECTER_BOIS;
                }
                // 3c. Craft progression (planches, bâtons, établi, pioche bois/pierre)
                if (baseCentre != null) {
                    if (effectuerCraftProgression()) {
                        etapeMoyenTerme = EtapeMoyenTerme.CRAFTER_OUTILS;
                        if (contient(sac, s -> s.is(Items.STONE_PICKAXE))) {
                            notifierEtapeBase("outils_pierre",
                                    "Tu viens de te fabriquer une pioche en pierre pour avancer plus vite sur la base.");
                        }
                    }
                    int buches = compterItemTag(sac, ItemTags.LOGS);
                    int planches = compterItemTag(sac, ItemTags.PLANKS);
                    int pierre = compterPierre();
                    BlocPlan prochainMur = prochainBlocBase(true);
                    BlocPlan prochainBloc = prochainBlocBase(false);
                    if (prochainBloc == null) {
                        etapeMoyenTerme = EtapeMoyenTerme.BASE_TERMINEE;
                        butLongTerme = ButLongTerme.EQUIPER_ET_AMELIORER;
                        actionCourtTerme = "base terminée !";
                        notifierEtapeBase("base_terminee",
                                "Tu viens de finir la base 5x5 pour le joueur ! Partage brièvement ta fierté.");
                    } else {
                        boolean manqueBuchesPourPlan = prochainBloc.type.defaultBlockState().is(BlockTags.LOGS) && buches == 0;
                        boolean manquePlanchesPourPlan = (prochainBloc.type.defaultBlockState().is(BlockTags.PLANKS) && planches == 0)
                                || (prochainBloc.type == Blocks.CRAFTING_TABLE && compterItemExact(sac, Items.CRAFTING_TABLE) == 0);
                        boolean manquePierrePourPlan = prochainBloc.type == Blocks.COBBLESTONE && pierre == 0;
                        // 3d. Manque de bois (pour piliers + planches + outils)
                        int equivBois = buches * 4 + planches;
                        if (manqueBuchesPourPlan || manquePlanchesPourPlan || (equivBois < 36 && buches < 12)) {
                            etapeMoyenTerme = EtapeMoyenTerme.COLLECTER_BOIS;
                            actionCourtTerme = "coupe du bois pour la base (" + buches + " bûches, " + planches + " planches)";
                            if (maintenant >= prochaineRechercheArbre) {
                                BlockPos arbre = chercherArbreNaturel(28);
                                if (arbre != null && allerVers(arbre.getX() + 0.5, arbre.getY(), arbre.getZ() + 0.5, 1.0, 1)) {
                                    dernierArbreVu = arbre;
                                    objectif = Objectif.COUPER_BOIS; blocCible = arbre;
                                    buchesRestantes = 4 + random.nextInt(3);
                                    intention = "récolter le bois nécessaire à la base";
                                    activiteActuelle = actionCourtTerme;
                                    return true;
                                }
                                prochaineRechercheArbre = maintenant + 4_500L;
                            }
                            Vec3 destBois = choisirCapInedit();
                            if (destBois != null && allerVers(destBois.x, destBois.y, destBois.z, 1.0, 0)) {
                                objectif = Objectif.EXPLORER; destExplore = destBois;
                                activiteActuelle = "cherche des arbres pour la base";
                                return true;
                            }
                        }
                        // 3e. Besoin de pierre (base des murs + pioche en pierre)
                        if (manquePierrePourPlan || (prochainMur != null && pierre < 14)) {
                            etapeMoyenTerme = EtapeMoyenTerme.MINER_PIERRE;
                            actionCourtTerme = "mine de la pierre pour la base (" + pierre + "/14)";
                            if (maintenant >= prochaineRecherchePierre) {
                                BlockPos roche = chercherPierreNaturelle(24);
                                if (roche != null && allerVers(roche.getX() + 0.5, roche.getY(), roche.getZ() + 0.5, 1.0, 1)) {
                                    objectif = Objectif.MINER_PIERRE; blocCible = roche;
                                    buchesRestantes = Math.min(8, 16 - pierre);
                                    intention = "récolter la pierre nécessaire aux fondations et à la pioche";
                                    activiteActuelle = actionCourtTerme;
                                    return true;
                                }
                                prochaineRecherchePierre = maintenant + 5_000L;
                            }
                            Vec3 destPierre = choisirCapInedit();
                            if (destPierre != null && allerVers(destPierre.x, destPierre.y, destPierre.z, 1.0, 0)) {
                                objectif = Objectif.EXPLORER; destExplore = destPierre;
                                activiteActuelle = "cherche de la pierre pour la base";
                                return true;
                            }
                        }
                        // 3f. Pose réelle des blocs de murs puis du toit
                        if (aMateriauPour(prochainBloc)) {
                            boolean estMur = prochainBloc.pos.getY() < baseCentre.getY() + 3;
                            etapeMoyenTerme = estMur ? EtapeMoyenTerme.CONSTRUIRE_MURS : EtapeMoyenTerme.CONSTRUIRE_TOIT;
                            if (!estMur) {
                                notifierEtapeBase("murs_finis",
                                        "Tu as fini les murs de la base et tu passes maintenant au toit.");
                            }
                            actionCourtTerme = (estMur ? "construit les murs (" : "pose le toit (")
                                    + progressionBase + "/" + totalBlocsBase + ")";
                            boolean cheminOk = allerVers(prochainBloc.pos.getX() + 0.5, baseCentre.getY(), prochainBloc.pos.getZ() + 0.5, 1.0, 2)
                                    || allerVers(baseCentre.getX() + 0.5, baseCentre.getY(), baseCentre.getZ() + 0.5, 1.0, 2);
                            if (cheminOk) {
                                objectif = Objectif.POSER_BLOC_BASE;
                                blocPlanCible = prochainBloc;
                                blocCible = prochainBloc.pos;
                                intention = "construire la base bloc par bloc";
                                activiteActuelle = actionCourtTerme;
                                return true;
                            }
                        }
                    }
                }
            }
            // 4. Long terme EQUIPER_ET_AMELIORER (réserve utile de bois/pierre sans errer dans l'eau)
            int buchesStock = compterItemTag(sac, ItemTags.LOGS);
            if (buchesStock < 8 && maintenant >= prochaineRechercheArbre) {
                actionCourtTerme = "fait une réserve de bois (" + buchesStock + "/8)";
                BlockPos arbre = chercherArbreNaturel(26);
                if (arbre != null && allerVers(arbre.getX() + 0.5, arbre.getY(), arbre.getZ() + 0.5, 1.0, 1)) {
                    dernierArbreVu = arbre;
                    objectif = Objectif.COUPER_BOIS; blocCible = arbre;
                    buchesRestantes = 3;
                    activiteActuelle = actionCourtTerme;
                    return true;
                }
                prochaineRechercheArbre = maintenant + 4_500L;
            }
            if (compterPierre() < 16 && maintenant >= prochaineRecherchePierre) {
                actionCourtTerme = "fait une réserve de pierre (" + compterPierre() + "/16)";
                BlockPos roche = chercherPierreNaturelle(24);
                if (roche != null && allerVers(roche.getX() + 0.5, roche.getY(), roche.getZ() + 0.5, 1.0, 1)) {
                    objectif = Objectif.MINER_PIERRE; blocCible = roche;
                    buchesRestantes = 5;
                    activiteActuelle = actionCourtTerme;
                    return true;
                }
                prochaineRecherchePierre = maintenant + 5_000L;
            }
            // Sinon rejoint la base ou avance vers un cap sec inédit (zéro rotation tête en boucle)
            if (baseCentre != null && distanceToSqr(Vec3.atCenterOf(baseCentre)) > 14 * 14) {
                actionCourtTerme = "retourne à la base";
                if (allerVers(baseCentre.getX() + 0.5, baseCentre.getY(), baseCentre.getZ() + 0.5, 1.0, 2)) {
                    objectif = Objectif.EXPLORER;
                    destExplore = Vec3.atCenterOf(baseCentre);
                    activiteActuelle = actionCourtTerme;
                    return true;
                }
            }
            Vec3 capSec = choisirCapInedit();
            if (capSec != null && allerVers(capSec.x, capSec.y, capSec.z, 1.0, 0)) {
                objectif = Objectif.EXPLORER;
                destExplore = capSec;
                activiteActuelle = actionCourtTerme;
                return true;
            }
            // Dernier recours : courte pause calme sans secouer la tête dans tous les sens
            planActuel = PlanHumain.AUCUN;
            objectif = Objectif.AUCUN;
            pauseCourte = 10;
            return false;
        }

        private Vec3 choisirCapInedit() {
            BlockPos moi = blockPosition();
            for (int essai = 0; essai < 12; essai++) {
                float ecartMax = essai < 5 ? 50.0F : 95.0F;
                float angleDeg = capExploration + (essai == 0 ? 0.0F : (random.nextFloat() - 0.5F) * ecartMax * 2.0F);
                float rad = angleDeg * Mth.DEG_TO_RAD;
                int dist = essai < 8 ? (9 + random.nextInt(8)) : (5 + random.nextInt(6));
                int tx = moi.getX() + (int) Math.round(-Mth.sin(rad) * dist);
                int tz = moi.getZ() + (int) Math.round(Mth.cos(rad) * dist);
                BlockPos test = new BlockPos(tx, moi.getY(), tz);
                if (estProchePointRecent(test, 8.0) && essai < 7) continue;
                if (secteursVisites.contains(cleSecteur(tx, tz)) && essai < 4) continue;
                for (int dy = 6; dy >= -7; dy--) {
                    BlockPos p = new BlockPos(tx, moi.getY() + dy, tz);
                    if (estTerreFerme(p) && !estPositionBloquee(p) && !estBiomeAquatique(p) && level().getFluidState(p.below()).isEmpty() && trajetSansEau(moi, p)) {
                        Path c = getNavigation().createPath(p, 1);
                        if (c != null && c.canReach()) {
                            capExploration = angleDeg;
                            return Vec3.atCenterOf(p);
                        }
                    }
                }
            }
            capExploration = (capExploration + 65.0F + random.nextFloat() * 35.0F) % 360.0F;
            return null;
        }

        @Override
        public boolean canContinueToUse() {
            if (mode != Mode.OBJECTIF || ecritureChatActive || enAttenteReponse || reste || suit != null
                    || guideCible != null || proie != null || terreAMiner > 0 || boisOrdreActif || gesteExpressif != null) return false;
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
                case MINER_PIERRE -> tickMinerPierre();
                case POSER_BLOC_BASE -> tickPoserBlocBase();
                case PREPARER_BASE -> tickPreparerBase();
                case EXPLORER -> tickExplorer();
                case CUEILLIR_FLEURS -> tickCueillirFleur();
                case OFFRIR_CADEAU -> tickOffrirCadeau();
                case OBSERVER_JOUEUR -> tickObserverJoueur();
                case INVENTAIRE_PAUSE -> tickInventairePause();
                case ANALYSER_ENVIRONS -> tickAnalyserEnvirons();
                default -> objectif = Objectif.AUCUN;
            }
        }

        private void tickObserverJoueur() {
            arreterMouvement();
            if (destinataire == null || !destinataire.isAlive() || duree >= 42) {
                objectif = Objectif.AUCUN;
                return;
            }
            Vec3 oeilDestinataire = destinataire.getEyePosition();
            getLookControl().setLookAt(oeilDestinataire.x, oeilDestinataire.y, oeilDestinataire.z, 20.0F, 18.0F);
        }

        private boolean aMateriauPour(BlocPlan bp) {
            if (bp.type == Blocks.CRAFTING_TABLE) return compterItemExact(sac, Items.CRAFTING_TABLE) > 0;
            if (bp.type == Blocks.COBBLESTONE) return compterPierre() > 0;
            if (bp.type.defaultBlockState().is(BlockTags.LOGS)) return compterItemTag(sac, ItemTags.LOGS) > 0;
            if (bp.type.defaultBlockState().is(BlockTags.PLANKS)) return compterItemTag(sac, ItemTags.PLANKS) > 0;
            return false;
        }

        private BlockPos trouverFoliageBase() {
            if (baseCentre == null) return null;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    for (int dy = 0; dy <= 2; dy++) {
                        BlockPos p = baseCentre.offset(dx, dy, dz);
                        if (estBlocInstantane(level().getBlockState(p))) return p.immutable();
                    }
                }
            }
            return null;
        }

        private void tickPreparerBase() {
            if (blocCible == null || !estBlocInstantane(level().getBlockState(blocCible))) {
                objectif = Objectif.AUCUN;
                return;
            }
            if (distanceToSqr(Vec3.atCenterOf(blocCible)) > 9.0) {
                if (getNavigation().isDone() && !allerVers(blocCible.getX() + 0.5, blocCible.getY(), blocCible.getZ() + 0.5, 1.0, 0)) {
                    objectif = Objectif.AUCUN;
                }
                return;
            }
            casserInstantaneEnMarchant(blocCible, estFleurInstant(level().getBlockState(blocCible)));
            objectif = Objectif.AUCUN;
        }

        private void tickMinerPierre() {
            if (blocCible == null || (!level().getBlockState(blocCible).is(BlockTags.BASE_STONE_OVERWORLD)
                    && !level().getBlockState(blocCible).is(Blocks.COBBLESTONE))) {
                objectif = Objectif.AUCUN;
                return;
            }
            double distSqr = distanceToSqr(Vec3.atCenterOf(blocCible));
            if (distSqr > 16.0) {
                setSprinting(distSqr > 25.0);
                if (getNavigation().isDone() || --recalcul <= 0) {
                    recalcul = 28;
                    if (!allerVers(blocCible.getX() + 0.5, blocCible.getY(), blocCible.getZ() + 0.5, 1.0, 1)) {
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
            tempsCasse = outil.is(Items.STONE_PICKAXE) ? 14 : (outil.is(Items.WOODEN_PICKAXE) ? 20 : 32);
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
            sac.addItem(new ItemStack(etat.is(Blocks.STONE) ? Items.COBBLESTONE : etat.getBlock().asItem()));
            monde.destroyBlock(blocCible, false);
            level().destroyBlockProgress(getId(), blocCible, -1);
            coups = 0;
            buchesRestantes--;
            setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            objectif = Objectif.AUCUN;
        }

        private void tickPoserBlocBase() {
            if (blocPlanCible == null || dejaConstruit(blocPlanCible)) {
                objectif = Objectif.AUCUN;
                return;
            }
            double distSqr = distanceToSqr(Vec3.atCenterOf(blocPlanCible.pos));
            if (distSqr > 28.0) {
                if (getNavigation().isDone() || --recalcul <= 0) {
                    recalcul = 24;
                    boolean ok = allerVers(blocPlanCible.pos.getX() + 0.5, baseCentre.getY(), blocPlanCible.pos.getZ() + 0.5, 1.0, 2)
                            || allerVers(baseCentre.getX() + 0.5, baseCentre.getY(), baseCentre.getZ() + 0.5, 1.0, 2);
                    if (!ok) {
                        bloquerPositionCourante(15_000L);
                        objectif = Objectif.AUCUN;
                    }
                }
                return;
            }
            arreterMouvement();
            getLookControl().setLookAt(blocPlanCible.pos.getX() + 0.5, blocPlanCible.pos.getY() + 0.5, blocPlanCible.pos.getZ() + 0.5);
            if (++coups < 6) return;
            BlockState actuel = level().getBlockState(blocPlanCible.pos);
            if (!actuel.isAir() && !estBlocInstantane(actuel)) {
                level().destroyBlock(blocPlanCible.pos, true);
            }
            if (consommerBlocPourPlan(blocPlanCible)) {
                BlockState aPoser = blocPlanCible.type.defaultBlockState();
                level().setBlock(blocPlanCible.pos, aPoser, 3);
                SoundType son = aPoser.getSoundType();
                level().playSound(null, blocPlanCible.pos, son.getPlaceSound(), SoundSource.BLOCKS, 0.75F, 0.95F + random.nextFloat() * 0.1F);
                swing(InteractionHand.MAIN_HAND);
                progressionBase++;
            }
            blocPlanCible = null;
            objectif = Objectif.AUCUN;
        }

        private void tickInventairePause() {
            arreterMouvement();
            if (duree >= 10) {
                objectif = Objectif.AUCUN;
            }
        }

        private void tickAnalyserEnvirons() {
            arreterMouvement();
            // Deux brefs regards asymétriques vers des directions/repères réels (0 rotation radar 360°)
            if (duree <= dureeCoupOeil1) {
                float rad = angleCoupOeil1 * Mth.DEG_TO_RAD;
                getLookControl().setLookAt(
                        getX() - Mth.sin(rad) * 7.0,
                        getEyeY() + pitchCoupOeil1,
                        getZ() + Mth.cos(rad) * 7.0,
                        24.0F, 18.0F
                );
                return;
            }
            if (duree <= dureeRegardTotal) {
                if (dernierArbreVu != null && dernierArbreVu.distSqr(blockPosition()) < 26 * 26) {
                    getLookControl().setLookAt(dernierArbreVu.getX() + 0.5, dernierArbreVu.getY() + 1.5, dernierArbreVu.getZ() + 0.5, 22.0F, 18.0F);
                } else {
                    float rad = angleCoupOeil2 * Mth.DEG_TO_RAD;
                    getLookControl().setLookAt(
                            getX() - Mth.sin(rad) * 7.0,
                            getEyeY() + pitchCoupOeil2,
                            getZ() + Mth.cos(rad) * 7.0,
                            22.0F, 18.0F
                    );
                }
                return;
            }
            scannerReperesReels();
            objectif = Objectif.AUCUN;
            besoinScan = false;
            if (choisirObjectif()) {
                duree = 0;
                coups = 0;
                recalcul = 0;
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
                setSprinting(distSqr > 20.0);
                if (getNavigation().isDone() || --recalcul <= 0) {
                    recalcul = 28;
                    if (!allerVers(blocCible.getX() + 0.5, blocCible.getY(), blocCible.getZ() + 0.5, 1.0, 1)) {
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
            if (d < 6.5 || getNavigation().isDone()) {
                enregistrerPointRecent(blockPosition());
                scannerReperesReels();
                planActuel = PlanHumain.AUCUN;
                objectif = Objectif.AUCUN;
                duree = 0;
                // Enchaîne directement vers le cap suivant en courbant naturellement la marche (sans s'arrêter tourner sur place)
                if (!choisirObjectif()) {
                    setSprinting(false);
                }
            }
        }

        private void tickCueillirFleur() {
            if (blocCible == null || !estFleurInstant(level().getBlockState(blocCible))) {
                objectif = Objectif.AUCUN; return;
            }
            double distSqr = distanceToSqr(Vec3.atCenterOf(blocCible));
            if (distSqr > 9.0) {
                if (getNavigation().isDone()) {
                    if (--recalcul <= 0) {
                        recalcul = 18;
                        if (duree > 60 || !allerVers(blocCible.getX() + 0.5, blocCible.getY(), blocCible.getZ() + 0.5, 1.0, 0)) {
                            bloquerPositionCourante(25_000L);
                            objectif = Objectif.AUCUN;
                        }
                    }
                }
                return;
            }
            // Multitâche joueur : cueille la fleur instantanée SANS arrêter de marcher
            getLookControl().setLookAt(blocCible.getX() + 0.5, blocCible.getY() + 0.3, blocCible.getZ() + 0.5, 28.0F, 24.0F);
            casserInstantaneEnMarchant(blocCible, true);
            objectif = Objectif.AUCUN;
        }

        private void tickOffrirCadeau() {
            if (destinataire == null || !destinataire.isAlive()) { objectif = Objectif.AUCUN; return; }
            double d = distanceToSqr(destinataire);
            if (d <= 12.25) {
                Vec3 oeilD = destinataire.getEyePosition();
                getLookControl().setLookAt(oeilD.x, oeilD.y, oeilD.z, 26.0F, 22.0F);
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
                getNavigation().moveTo(destinataire, 1.0);
            }
        }

        @Override
        public void stop() {
            if (blocCible != null) level().destroyBlockProgress(getId(), blocCible, -1);
            setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            setPose(Pose.STANDING);
            arreterMouvement();
            blocCible = null; blocPlanCible = null; destExplore = null; destinataire = null;
            objectif = Objectif.AUCUN;
            pauseCourte = 0;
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
            if (aSonPropreCerveau()) return false;
            if (mode != Mode.ENNUI || butLongTerme == ButLongTerme.CONSTRUIRE_BASE || ecritureChatActive || enAttenteReponse || reste || suit != null
                    || guideCible != null || proie != null || terreAMiner > 0 || --pause > 0) return false;
            if (System.currentTimeMillis() - debutMode > 12_000L) {
                changerMode(Mode.OBJECTIF);
                return false;
            }
            return choisirBricole();
        }

        private boolean choisirBricole() {
            // Zéro casse aléatoire d'herbe ou de feuilles : retourne directement au mode principal
            bloc = null; cible = null;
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
                if (d >= 9.0) {
                    if (getNavigation().isDone()) {
                        tache = EnnuiTache.RIEN;
                    }
                    return;
                }
                // Multitâche joueur : casse herbe et feuilles à portée sans stopper la marche
                getLookControl().setLookAt(bloc.getX() + 0.5, bloc.getY() + 0.5, bloc.getZ() + 0.5, 28.0F, 24.0F);
                BlockState etat = level().getBlockState(bloc);
                if (etat.is(BlockTags.LEAVES) || estHerbeInstant(etat)) {
                    swing(InteractionHand.MAIN_HAND);
                    level().levelEvent(2001, bloc, Block.getId(etat));
                    if (level() instanceof ServerLevel monde) {
                        for (ItemStack drop : Block.getDrops(etat, monde, bloc, null)) sac.addItem(drop);
                    }
                    level().destroyBlock(bloc, false);
                }
                tache = EnnuiTache.RIEN;
            } else if (cible != null && (distanceToSqr(cible) < 4.5 || getNavigation().isDone())) {
                tache = EnnuiTache.RIEN;
            }
        }

        @Override
        public void stop() {
            bloc = null; cible = null; tache = EnnuiTache.RIEN;
            pause = 0;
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
            recalcul = 0; ecritureChatActive = false; enAttenteReponse = false; entityData.set(EN_ECRITURE, false); if (mode == Mode.SOCIAL) changerMode(Mode.OBJECTIF);
            activiteActuelle = "fuit un creeper qui va exploser";
            setPose(Pose.STANDING); setSprinting(true);
        }
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void tick() {
            if (danger == null || !danger.isAlive()) {
                arreterMouvement();
                return;
            }
            getLookControl().setLookAt(danger.getEyePosition());
            if (--recalcul <= 0) {
                recalcul = 8;
                Vec3 fuite = DefaultRandomPos.getPosAway(NpcEntity.this, 11, 4, danger.position());
                if (fuite != null) getNavigation().moveTo(fuite.x, fuite.y, fuite.z, 1.0);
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
            if (cible == null || !cible.isAlive() || suit == null || ecritureChatActive) {
                arreterMouvement();
                return;
            }
            if (!estFemme()) getLookControl().setLookAt(cible.getEyePosition());
            double distSqr = distanceToSqr(cible);
            if (!estFemme() && distSqr > 48 * 48 && cible.onGround()) {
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
                getNavigation().moveTo(ox, cible.getY(), oz, joueurSneak ? VITESSE_SNEAK : 1.0);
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
            combatActif = true; ecritureChatActive = false; enAttenteReponse = false; entityData.set(EN_ECRITURE, false); if (mode == Mode.SOCIAL) changerMode(Mode.OBJECTIF); torcheSortie = false;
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
                if (duree % 7 == 1) getNavigation().moveTo(proie, 1.0);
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

    /** Ordre explicite de couper du bois : balaie d'abord du regard pour voir un vrai arbre, puis court vers lui et coupe. */
    private class CouperBoisOrdreGoal extends Goal {
        private BlockPos bloc;
        private BlockPos origineArbre;
        private BlockPos dernierPointCoupe;
        private BlockPos pointInspection;
        private int coups;
        private int recalcul;
        private int tempsCasse = 22;
        private int buchesCoupees;
        private int echecsRecherche;
        private int sweepTicks;
        private int pauseInspection;
        private int anglesTestes;
        private int feuillesEcartees;
        private long prochaineRechercheMs;
        private boolean soupconBoisCache;
        private float yawBaseSweep;

        CouperBoisOrdreGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }

        @Override public boolean canUse() { return boisOrdreActif && !ecritureChatActive; }
        @Override public boolean canContinueToUse() { return boisOrdreActif && !ecritureChatActive; }
        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void start() {
            bloc = null;
            origineArbre = null;
            dernierPointCoupe = null;
            pointInspection = null;
            coups = 0;
            recalcul = 0;
            buchesCoupees = 0;
            echecsRecherche = 0;
            sweepTicks = 0;
            pauseInspection = 0;
            anglesTestes = 0;
            feuillesEcartees = 0;
            prochaineRechercheMs = 0L;
            soupconBoisCache = false;
            yawBaseSweep = getYHeadRot();
            setPose(Pose.STANDING);
        }

        private BlockPos trouverProchainArbre() {
            if (dernierPointCoupe != null) {
                BlockPos suite = chercherBucheAdjacenteVisible(dernierPointCoupe);
                if (suite != null) return suite;
            }
            BlockPos arbre = chercherArbreNaturel(boisInfini ? 36 : 28);
            if (arbre != null) {
                origineArbre = arbre.immutable();
                dernierPointCoupe = null;
                pointInspection = null;
                anglesTestes = 0;
                feuillesEcartees = 0;
                soupconBoisCache = false;
                return arbre.immutable();
            }
            return null;
        }

        @Override
        public void tick() {
            if (!sac.canAddItem(new ItemStack(Items.OAK_LOG))) {
                int totalPlein = compterItemTag(sac, ItemTags.LOGS);
                boolean etaitOrdre = boisOrdreDuJoueur;
                boisOrdreActif = false;
                boisInfini = false;
                if (etaitOrdre) {
                    terminer("ton inventaire est plein (" + totalPlein + " bûches au total)",
                            "a son inventaire plein (" + totalPlein + " bûches).");
                } else {
                    noter("ton inventaire est plein (" + totalPlein + " bûches au total)");
                }
                return;
            }
            if (bloc == null || !level().getBlockState(bloc).is(BlockTags.LOGS)) {
                oublierBloc();
                if (soupconBoisCache && origineArbre != null) {
                    BlockPos ref = dernierPointCoupe != null ? dernierPointCoupe : origineArbre;
                    BlockPos visibleMaintenant = chercherBucheVisibleAutour(origineArbre);
                    if (visibleMaintenant != null) {
                        bloc = visibleMaintenant;
                        pointInspection = null;
                        pauseInspection = 0;
                        noter("en changeant d'angle tu as repéré une autre bûche cachée sur cet arbre");
                        return;
                    }
                    if (pauseInspection < 14) {
                        arreterMouvement();
                        getLookControl().setLookAt(ref.getX() + 0.5, ref.getY() + 4.2, ref.getZ() + 0.5, 32.0F, 28.0F);
                        pauseInspection++;
                        return;
                    }
                    if (feuillesEcartees < 3) {
                        BlockPos feuille = chercherFeuilleQuiBloque(ref);
                        if (feuille != null && level() instanceof ServerLevel mondeFeuille) {
                            getLookControl().setLookAt(feuille.getX() + 0.5, feuille.getY() + 0.5, feuille.getZ() + 0.5);
                            swing(InteractionHand.MAIN_HAND);
                            mondeFeuille.destroyBlock(feuille, false);
                            feuillesEcartees++;
                            pauseInspection = 6;
                            noter("tu écartes des feuilles pour vérifier s'il reste des bûches cachées");
                            return;
                        }
                    }
                    if (anglesTestes < 3) {
                        if (pointInspection == null) {
                            pointInspection = choisirAngleInspection(origineArbre, anglesTestes);
                            if (pointInspection != null) {
                                allerVers(pointInspection.getX() + 0.5, pointInspection.getY(), pointInspection.getZ() + 0.5, 1.0, 1);
                                noter("tu fais le tour de l'arbre pour vérifier s'il reste des bûches hors de ta vue");
                                return;
                            }
                            anglesTestes = 3;
                        } else {
                            getLookControl().setLookAt(origineArbre.getX() + 0.5, origineArbre.getY() + 3.5, origineArbre.getZ() + 0.5, 26.0F, 24.0F);
                            if (getNavigation().isDone() || distanceToSqr(Vec3.atCenterOf(pointInspection)) <= 4.5) {
                                pointInspection = null;
                                anglesTestes++;
                                pauseInspection = 0;
                            }
                            return;
                        }
                    }
                    soupconBoisCache = false;
                    pointInspection = null;
                    noter("après avoir levé la tête et fait le tour de l'arbre, tu ne vois plus d'autre bûche");
                }
                long maintenantMs = System.currentTimeMillis();
                if (maintenantMs >= prochaineRechercheMs) {
                    bloc = trouverProchainArbre();
                    if (bloc == null) prochaineRechercheMs = maintenantMs + 2_500L;
                }
                if (bloc == null) {
                    // Balayage visuel rapide (2,5 s max) puis libère pour explorer ailleurs au lieu de geler.
                    if (esprit != null && sweepTicks < 50) {
                        arreterMouvement();
                        int etape = sweepTicks / 13;
                        float yaw = yawBaseSweep + etape * 90.0F;
                        float rad = yaw * Mth.DEG_TO_RAD;
                        getLookControl().setLookAt(getX() - Mth.sin(rad) * 12.0, getEyeY() + 0.4, getZ() + Mth.cos(rad) * 12.0, 34.0F, 22.0F);
                        sweepTicks++;
                        return;
                    }
                    if (++echecsRecherche >= 1) {
                        int totalFin = compterItemTag(sac, ItemTags.LOGS);
                        boolean etaitOrdre = boisOrdreDuJoueur;
                        boisOrdreActif = false;
                        boisInfini = false;
                        NpcLlama.LOG.info("[bois] aucun arbre vu après balayage 360° en {}", blockPosition().toShortString());
                        if (etaitOrdre && buchesCoupees == 0) {
                            terminer("tu ne vois aucun arbre autour de toi après avoir regardé partout",
                                    "ne voit pas d'arbre autour d'elle.");
                        } else if (buchesCoupees == 0) {
                            noter("tu ne vois aucun arbre autour de toi après avoir regardé partout");
                        } else {
                            noter("tu ne vois plus d'autre arbre autour de toi (" + totalFin + " bûches dans ton inventaire)");
                        }
                    }
                    return;
                }
                sweepTicks = 0;
                echecsRecherche = 0;
                recalcul = 0;
            }
            double distSqr = distanceToSqr(Vec3.atCenterOf(bloc));
            double horizSqr = (bloc.getX() + 0.5 - getX()) * (bloc.getX() + 0.5 - getX())
                    + (bloc.getZ() + 0.5 - getZ()) * (bloc.getZ() + 0.5 - getZ());
            boolean porteeHaute = horizSqr <= 12.25 && bloc.getY() >= getY() - 1.5 && bloc.getY() <= getY() + 5.5;
            if (distSqr > 25.0 && !porteeHaute) {
                setPose(Pose.STANDING);
                setSprinting(distSqr > 24.0);
                if (getNavigation().isDone() || --recalcul <= 0) {
                    recalcul = 28;
                    BlockPos sol = trouverSolAutour(bloc);
                    double tx = sol != null ? sol.getX() + 0.5 : bloc.getX() + 0.5;
                    double ty = sol != null ? sol.getY() : bloc.getY();
                    double tz = sol != null ? sol.getZ() + 0.5 : bloc.getZ() + 0.5;
                    if (!allerVers(tx, ty, tz, 1.0, 2) && !allerVers(tx, ty, tz, 1.0, 3)) {
                        positionsBloquees.put(bloc.immutable(), System.currentTimeMillis() + 60_000L);
                        bloquerPositionCourante(25_000L);
                        oublierBloc();
                    }
                }
                return;
            }
            arreterMouvement();
            BlockState etat = level().getBlockState(bloc);
            getLookControl().setLookAt(bloc.getX() + 0.5, bloc.getY() + 0.5, bloc.getZ() + 0.5);
            ItemStack outil = choisirOutilReelPour(etat);
            setItemSlot(EquipmentSlot.MAINHAND, outil);
            setDropChance(EquipmentSlot.MAINHAND, 0.0F);
            tempsCasse = outil.isEmpty() ? 26 : 14;
            coups++;
            if (coups % 5 == 1) {
                swing(InteractionHand.MAIN_HAND);
                SoundType son = etat.getSoundType();
                level().playSound(null, bloc, son.getHitSound(), SoundSource.BLOCKS, 0.45F, 0.9F + random.nextFloat() * 0.2F);
                if (level() instanceof ServerLevel monde) {
                    monde.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, etat),
                            bloc.getX() + 0.5, bloc.getY() + 0.5, bloc.getZ() + 0.5,
                            4, 0.22, 0.22, 0.22, 0.04);
                }
            }
            level().destroyBlockProgress(getId(), bloc, Math.min(9, coups * 10 / tempsCasse));
            if (coups < tempsCasse) return;
            ServerLevel monde = (ServerLevel) level();
            monde.levelEvent(2001, bloc, Block.getId(etat));
            sac.addItem(new ItemStack(etat.getBlock()));
            monde.destroyBlock(bloc, false);
            level().destroyBlockProgress(getId(), bloc, -1);
            BlockPos ancien = bloc.immutable();
            dernierPointCoupe = ancien;
            if (origineArbre == null) origineArbre = ancien;
            // Pas de règle "arbre = above()" : cherche seulement une bûche réellement visible/collée à l'entaille.
            BlockPos prochaine = chercherBucheAdjacenteVisible(ancien);
            bloc = prochaine;
            if (bloc == null) {
                soupconBoisCache = voitFeuillageAutour(ancien);
                pauseInspection = 0;
                if (soupconBoisCache) {
                    noter("tu as coupé une bûche mais tu vois du feuillage au-dessus : il y en a peut-être d'autres cachées");
                }
            }
            coups = 0;
            buchesCoupees++;
            int totalBuches = compterItemTag(sac, ItemTags.LOGS);
            if (notifierPremierBois && boisOrdreDuJoueur) {
                notifierPremierBois = false;
                terminer("tu viens de couper une bûche et elle est maintenant dans ton inventaire (" + totalBuches + " bûches au total)",
                        "vient de mettre une bûche dans son inventaire.");
            } else {
                notifierPremierBois = false;
                noter("tu coupes du bois (" + totalBuches + " bûches dans ton inventaire)");
            }
            if (!boisInfini && --boisRestants <= 0) {
                boisOrdreActif = false;
            }
        }

        private void oublierBloc() {
            if (bloc != null) level().destroyBlockProgress(getId(), bloc, -1);
            bloc = null;
            coups = 0;
        }

        @Override
        public void stop() {
            oublierBloc();
            setSprinting(false);
            setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            arreterMouvement();
        }
    }

    /** Exécute les gestes expressifs choisis spontanément par l'IA (sautiller, sneak/approcher, regarder autour, salut). */
    private class GesteExpressifGoal extends Goal {
        private int tick;
        private int directionSaut = 1;
        private Player cible;

        GesteExpressifGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }

        @Override
        public boolean canUse() {
            return gesteExpressif != null && gesteExpressifTicks > 0 && !ecritureChatActive
                    && !combatActif && proie == null && !boisOrdreActif && terreAMiner <= 0;
        }

        @Override
        public boolean canContinueToUse() {
            return canUse();
        }

        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void start() {
            tick = 0;
            directionSaut = random.nextBoolean() ? 1 : -1;
            cible = gesteExpressifJoueur == null ? null : level().getPlayerByUUID(gesteExpressifJoueur);
            if (cible == null) cible = level().getNearestPlayer(NpcEntity.this, 24);
        }

        @Override
        public void tick() {
            Geste gesteActif = gesteExpressif;
            if (gesteActif == null || gesteExpressifTicks <= 0 || ecritureChatActive) {
                arreterMouvement();
                return;
            }
            tick++;
            gesteExpressifTicks--;
            if (cible == null || !cible.isAlive()) {
                cible = level().getNearestPlayer(NpcEntity.this, 24);
            }
            switch (gesteActif) {
                case REGARDER_AUTOUR -> {
                    arreterMouvement();
                    setPose(Pose.STANDING);
                    if (tick == 1) {
                        float ref = cible != null
                                ? (float) (Mth.atan2(cible.getZ() - getZ(), cible.getX() - getX()) * (180.0 / Math.PI)) - 90.0F
                                : getYRot();
                        preparerCoupsOeil(ref);
                    }
                    if (tick <= dureeCoupOeil1) {
                        float rad = angleCoupOeil1 * Mth.DEG_TO_RAD;
                        getLookControl().setLookAt(getX() - Mth.sin(rad) * 7.0, getEyeY() + pitchCoupOeil1, getZ() + Mth.cos(rad) * 7.0, 24.0F, 18.0F);
                    } else if (tick <= dureeRegardTotal) {
                        float rad = angleCoupOeil2 * Mth.DEG_TO_RAD;
                        getLookControl().setLookAt(getX() - Mth.sin(rad) * 7.0, getEyeY() + pitchCoupOeil2, getZ() + Mth.cos(rad) * 7.0, 22.0F, 18.0F);
                    } else if (cible != null) {
                        Vec3 oeil = cible.getEyePosition();
                        getLookControl().setLookAt(oeil.x, oeil.y, oeil.z, 24.0F, 20.0F);
                    }
                    // Tourner la tête fait réellement pivoter sa caméra OpenGL continue (CameraPnj).
                }
                case SAUTILLER -> {
                    setPose(Pose.STANDING);
                    if (cible != null) {
                        Vec3 oeil = cible.getEyePosition();
                        getLookControl().setLookAt(oeil.x, oeil.y, oeil.z, 26.0F, 20.0F);
                        if (tick % 10 == 1) {
                            double angle = Math.atan2(getZ() - cible.getZ(), getX() - cible.getX()) + directionSaut * 0.85;
                            double rayon = 2.6;
                            getNavigation().moveTo(cible.getX() + Math.cos(angle) * rayon, cible.getY(), cible.getZ() + Math.sin(angle) * rayon, 1.0);
                        }
                    }
                    if (onGround() && tick % 9 == 2) {
                        getJumpControl().jump();
                    }
                }
                case SNEAK_APPROCHE -> {
                    setPose(Pose.CROUCHING);
                    setSprinting(false);
                    if (cible != null) {
                        Vec3 oeil = cible.getEyePosition();
                        getLookControl().setLookAt(oeil.x, oeil.y, oeil.z, 22.0F, 18.0F);
                        double d = distanceToSqr(cible);
                        if (d > 2.4 * 2.4 && tick % 8 == 1) {
                            getNavigation().moveTo(cible.getX(), cible.getY(), cible.getZ(), VITESSE_SNEAK);
                        } else if (d <= 2.4 * 2.4) {
                            arreterMouvement();
                        }
                    }
                }
                case SALUER -> {
                    arreterMouvement();
                    if (cible != null) {
                        Vec3 oeil = cible.getEyePosition();
                        getLookControl().setLookAt(oeil.x, oeil.y, oeil.z, 24.0F, 20.0F);
                    }
                    // Double petit crouch amical typique des joueurs Minecraft
                    boolean baisse = (tick >= 2 && tick <= 7) || (tick >= 12 && tick <= 17);
                    setPose(baisse ? Pose.CROUCHING : Pose.STANDING);
                }
                default -> gesteExpressifTicks = 0;
            }
        }

        @Override
        public void stop() {
            gesteExpressif = null;
            gesteExpressifTicks = 0;
            gesteExpressifJoueur = null;
            cible = null;
            setPose(Pose.STANDING);
            arreterMouvement();
        }
    }

    private class MinerGoal extends Goal {
        private BlockPos bloc; private int duree; private int coups;
        private int tempsTotal = 16; private final Set<BlockPos> rates = new HashSet<>();
        MinerGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }
        @Override public boolean canUse() { return terreAMiner > 0; }
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void start() { bloc = null; rates.clear(); }
        private boolean estBlocPierreOuMinerai(BlockState etat) {
            return etat.is(BlockTags.BASE_STONE_OVERWORLD)
                    || etat.is(Blocks.COBBLESTONE)
                    || etat.is(Blocks.GRAVEL)
                    || etat.is(BlockTags.COAL_ORES)
                    || etat.is(BlockTags.IRON_ORES)
                    || etat.is(BlockTags.COPPER_ORES);
        }
        private boolean blocExpose(BlockPos p) {
            return level().getBlockState(p.above()).getCollisionShape(level(), p.above()).isEmpty()
                    || level().getBlockState(p.north()).getCollisionShape(level(), p.north()).isEmpty()
                    || level().getBlockState(p.south()).getCollisionShape(level(), p.south()).isEmpty()
                    || level().getBlockState(p.east()).getCollisionShape(level(), p.east()).isEmpty()
                    || level().getBlockState(p.west()).getCollisionShape(level(), p.west()).isEmpty();
        }
        private boolean bonBloc(BlockPos p) {
            BlockState etat = level().getBlockState(p);
            BlockState dessus = level().getBlockState(p.above());
            Player j = demandeur == null ? null : level().getPlayerByUUID(demandeur);
            if (rates.contains(p) || p.equals(blockPosition().below())
                    || (j != null && p.equals(j.blockPosition().below()))) {
                return false;
            }
            if (minerPierre) {
                return p.getY() >= hauteurDepart - 2
                        && estBlocPierreOuMinerai(etat)
                        && etat.getFluidState().isEmpty()
                        && blocExpose(p);
            }
            return p.getY() >= hauteurDepart - 1
                    && etat.is(BlockTags.DIRT)
                    && dessus.getFluidState().isEmpty() && dessus.getCollisionShape(level(), p.above()).isEmpty();
        }
        private BlockPos chercher() {
            BlockPos moi = blockPosition(); BlockPos meilleur = null;
            int rx = minerPierre ? 12 : 8;
            int ry = minerPierre ? 3 : 2;
            for (BlockPos p : BlockPos.betweenClosed(moi.offset(-rx, -ry, -rx), moi.offset(rx, ry, rx))) {
                if (bonBloc(p) && (meilleur == null || p.distSqr(moi) < meilleur.distSqr(moi))) meilleur = p.immutable();
            }
            return meilleur;
        }
        @Override public void tick() {
            if (terreAMiner <= 0) return;
            Player j = demandeur == null ? null : level().getPlayerByUUID(demandeur);
            if (j == null || distanceToSqr(j) > 28 * 28) { terreAMiner = 0; minerPierre = false; return; }
            if (bloc == null || !bonBloc(bloc)) {
                oublierBloc(); bloc = chercher(); duree = 0;
                if (bloc == null) {
                    int pris = TERRE_VOULUE - terreAMiner; terreAMiner = 0;
                    String mat = minerPierre ? "de pierre" : "de terre";
                    minerPierre = false;
                    terminer("tu n'as plus trouvé " + mat + " ici, tu as miné " + pris + " blocs",
                            "ne trouve plus " + mat + " ici (" + pris + " blocs minés).");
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
            ItemStack outilDrop = choisirOutilReelPour(etat);
            for (ItemStack butin : Block.getDrops(etat, monde, bloc, null, NpcEntity.this, outilDrop)) Block.popResource(monde, bloc, butin);
            monde.destroyBlock(bloc, false);
            oublierBloc();
            if (terreInfinie) {
                terreAMiner = 999;
                if (!sac.canAddItem(new ItemStack(minerPierre ? Items.COBBLESTONE : Items.DIRT))) {
                    String mat = minerPierre ? "de la pierre" : "de la terre";
                    terreAMiner = 0; terreInfinie = false; minerPierre = false;
                    terminer("ton inventaire est plein, tu as arrêté de miner " + mat,
                            "a son inventaire plein.");
                }
            } else if (--terreAMiner == 0) {
                String mat = minerPierre ? "de pierre" : "de terre";
                minerPierre = false;
                terminer("tu viens de finir de miner " + TERRE_VOULUE + " blocs " + mat + ", ils sont autour de toi ou dans ton sac",
                        "a fini de miner " + TERRE_VOULUE + " blocs " + mat + ".");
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


    /**
     * Vraie recherche autonome de nourriture :
     * 1) Vérifie cadeaux et sac
     * 2) Ramasse tout aliment déjà au sol
     * 3) Cueille baies sucrées mûres, carottes, patates, blé, betteraves ou melons
     * 4) Sinon chasse un animal comestible (vache, cochon, mouton, poulet)
     */
    private class ChercherNourritureGoal extends Goal {
        private int recalcul;
        private int duree;
        private BlockPos cultureCible;
        private ItemEntity objetCible;

        ChercherNourritureGoal() { setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK)); }

        @Override public boolean canUse() { return nourritureOrdreActif && !ecritureChatActive && proie == null; }
        @Override public boolean canContinueToUse() { return nourritureOrdreActif && !ecritureChatActive && proie == null && duree < 20 * 45; }
        @Override public void start() { recalcul = 0; duree = 0; cultureCible = null; objetCible = null; }
        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override public void tick() {
            duree++;
            ServerPlayer sp = nourritureDemandeur == null ? joueurEnLignePrincipal()
                    : ((ServerLevel) level()).getServer().getPlayerList().getPlayer(nourritureDemandeur);

            // 1. Déjà de la nourriture dans le sac ou cadeaux ?
            if (contient(cadeaux, NpcEntity::bonneNourriture) || contient(sac, NpcEntity::bonneNourriture)) {
                if (nourriturePourDonner && sp != null) {
                    if (distanceToSqr(sp) <= 20.0) {
                        donnerNourritureAuJoueur(sp);
                        nourritureOrdreActif = false;
                        return;
                    }
                    if (recalcul-- <= 0) {
                        recalcul = 10;
                        allerVers(sp.getX(), sp.getY(), sp.getZ(), 1.0, 2);
                    }
                    getLookControl().setLookAt(sp.getEyePosition());
                    return;
                }
                noter("tu as déjà de la nourriture dans ton sac");
                nourritureOrdreActif = false;
                return;
            }

            // 2. Aliment posé au sol à proximité
            if (objetCible == null || !objetCible.isAlive()) {
                objetCible = level().getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(20, 6, 20),
                        o -> o.isAlive() && bonneNourriture(o.getItem()))
                        .stream().min(Comparator.comparingDouble(NpcEntity.this::distanceToSqr)).orElse(null);
            }
            if (objetCible != null) {
                if (distanceToSqr(objetCible) <= 4.0) {
                    ItemStack resteSac = cadeaux.addItem(objetCible.getItem().copy());
                    if (resteSac.isEmpty()) objetCible.discard();
                    else objetCible.setItem(resteSac);
                    objetCible = null;
                    return;
                }
                if (recalcul-- <= 0) {
                    recalcul = 10;
                    getNavigation().moveTo(objetCible, 1.0);
                }
                getLookControl().setLookAt(objetCible.getX(), objetCible.getY() + 0.2, objetCible.getZ());
                return;
            }

            // 3. Cueillir baies sucrées / carottes / patates / melons
            if (cultureCible == null || !estNourritureRecoltable(level().getBlockState(cultureCible))) {
                cultureCible = chercherNourritureRecoltable(20);
            }
            if (cultureCible != null) {
                if (blockPosition().distSqr(cultureCible) <= 9.0) {
                    recolterBlocNourriture(cultureCible);
                    cultureCible = null;
                    return;
                }
                if (recalcul-- <= 0) {
                    recalcul = 12;
                    allerVers(cultureCible.getX() + 0.5, cultureCible.getY(), cultureCible.getZ() + 0.5, 1.0, 1);
                }
                getLookControl().setLookAt(cultureCible.getX() + 0.5, cultureCible.getY() + 0.5, cultureCible.getZ() + 0.5);
                return;
            }

            // 4. Sinon chasser un animal comestible proche
            Mob gibierProche = level().getEntitiesOfClass(Animal.class, getBoundingBox().inflate(24, 6, 24),
                    a -> (a instanceof Cow || a instanceof Pig || a instanceof Sheep || a instanceof Chicken)
                            && !a.isBaby() && attaquable(a))
                    .stream().min(Comparator.comparingDouble(NpcEntity.this::distanceToSqr)).orElse(null);
            if (gibierProche != null) {
                proie = gibierProche;
                chasse = true;
                activiteActuelle = "chasse " + gibierProche.getName().getString() + " pour trouver à manger";
                return;
            }

            terminer("tu n'as trouvé aucune nourriture ni animal autour de vous",
                    "n'a trouvé aucune nourriture à proximité.");
            nourritureOrdreActif = false;
        }

        @Override public void stop() { arreterMouvement(); }
    }

    private boolean estNourritureRecoltable(BlockState s) {
        if (s.is(Blocks.MELON)) return true;
        if (s.is(Blocks.SWEET_BERRY_BUSH) && s.hasProperty(SweetBerryBushBlock.AGE)) {
            return s.getValue(SweetBerryBushBlock.AGE) >= 2;
        }
        if (s.getBlock() instanceof CropBlock crop) {
            return (s.is(Blocks.CARROTS) || s.is(Blocks.POTATOES) || s.is(Blocks.WHEAT) || s.is(Blocks.BEETROOTS))
                    && crop.isMaxAge(s);
        }
        return false;
    }

    private BlockPos chercherNourritureRecoltable(int rayon) {
        BlockPos centre = blockPosition();
        BlockPos meilleur = null;
        double dMin = Double.MAX_VALUE;
        for (int dx = -rayon; dx <= rayon; dx += 2) {
            for (int dz = -rayon; dz <= rayon; dz += 2) {
                for (int dy = -3; dy <= 3; dy++) {
                    BlockPos p = centre.offset(dx, dy, dz);
                    if (estNourritureRecoltable(level().getBlockState(p))) {
                        double d = p.distSqr(centre);
                        if (d < dMin) {
                            dMin = d;
                            meilleur = p.immutable();
                        }
                    }
                }
            }
        }
        return meilleur;
    }

    private void recolterBlocNourriture(BlockPos pos) {
        BlockState etat = level().getBlockState(pos);
        if (!(level() instanceof ServerLevel monde)) return;
        swing(InteractionHand.MAIN_HAND);
        if (etat.is(Blocks.SWEET_BERRY_BUSH)) {
            int quantite = 1 + random.nextInt(etat.getValue(SweetBerryBushBlock.AGE) >= 3 ? 3 : 2);
            cadeaux.addItem(new ItemStack(Items.SWEET_BERRIES, quantite));
            level().playSound(null, pos, SoundEvents.SWEET_BERRY_BUSH_PICK_BERRIES, SoundSource.BLOCKS, 1.0F, 1.0F);
            level().setBlock(pos, etat.setValue(SweetBerryBushBlock.AGE, 1), 2);
        } else {
            for (ItemStack drop : Block.getDrops(etat, monde, pos, null)) {
                if (bonneNourriture(drop)) cadeaux.addItem(drop);
                else sac.addItem(drop);
            }
            level().destroyBlock(pos, false);
        }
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
                                    ))
                    .stream().min(Comparator.comparingDouble(NpcEntity.this::distanceToSqr)).orElse(null);
            return ennemi != null;
        }
        @Override public boolean canContinueToUse() { return !reste && ennemi != null && ennemi.isAlive() && distanceToSqr(ennemi) < 18 * 18; }
        @Override public void start() {
            combatActif = true; ecritureChatActive = false; enAttenteReponse = false; entityData.set(EN_ECRITURE, false); if (mode == Mode.SOCIAL) changerMode(Mode.OBJECTIF); torcheSortie = false;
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
            if (ennemi == null || !ennemi.isAlive()) {
                arreterMouvement();
                return;
            }
            getLookControl().setLookAt(ennemi.getEyePosition());
            double distSqr = distanceToSqr(ennemi);
            if (--changeStrafe <= 0) { coteStrafe = -coteStrafe; changeStrafe = 22 + random.nextInt(14); }
            if (bouclierTicks > 0 && --bouclierTicks == 0) stopUsingItem();
            if (distSqr > 18) {
                setSprinting(distSqr > 64);
                if (tickCount % 7 == 0) getNavigation().moveTo(ennemi, 1.0);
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
