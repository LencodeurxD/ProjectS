package npcllama;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.Container;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

public class NpcEntity extends PathfinderMob {
    public enum Geste { SALUER, RIRE, FRAPPER }

    private static final EntityDataAccessor<String> APPARENCE =
            SynchedEntityData.defineId(NpcEntity.class, EntityDataSerializers.STRING);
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
    private final SimpleContainer cadeaux = new SimpleContainer(9); // Femme : ce qu'elle a trouvé pour le joueur
    private int faveurs;          // Sukuna : demandes qu'il veut bien accepter après un cadeau
    private long finOrdre;        // Sukuna : il n'obéit qu'un moment
    private boolean chasse;       // attaque décidée par le PNJ lui-même
    private long prochaineChasse;
    private long prochainGibier;
    private long prochainRepas;
    private long prochaineFleur;
    private long prochaineVantardise;

    public NpcEntity(EntityType<? extends NpcEntity> type, Level level) {
        super(type, level);
        setPersistenceRequired();
    }

    public static AttributeSupplier.Builder attributs() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.ATTACK_DAMAGE, 4.0)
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
        goalSelector.addGoal(1, new AttaquerGoal());
        goalSelector.addGoal(2, new DefendreGoal());
        goalSelector.addGoal(3, new MinerGoal());
        goalSelector.addGoal(4, new CueillirGoal());
        goalSelector.addGoal(5, new RamasserGoal());
        goalSelector.addGoal(6, new SuivreGoal());
        goalSelector.addGoal(7, new AventureGoal());
        goalSelector.addGoal(8, new BaladeGoal());
        goalSelector.addGoal(9, new LookAtPlayerGoal(this, Player.class, 8.0F));
        goalSelector.addGoal(10, new RandomLookAroundGoal(this));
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
        reste = false;
        if (joueur == null) {
            getNavigation().stop();
        }
    }

    public void rester() {
        suit = null;
        reste = true;
        getNavigation().stop();
    }

    // ---------- Le sac ----------

    /** Clic droit sur le PNJ : on ouvre son sac comme un coffre. */
    @Override
    protected InteractionResult mobInteract(Player joueur, InteractionHand main) {
        if (main != InteractionHand.MAIN_HAND) {
            return InteractionResult.PASS;
        }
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

    /** Vide le sac au sol : rien ne doit disparaître si le PNJ part ou meurt. */
    public void lacherSac() {
        for (int i = 0; i < sac.getContainerSize(); i++) {
            ItemStack pile = sac.removeItemNoUpdate(i);
            if (!pile.isEmpty()) {
                Containers.dropItemStack(level(), getX(), getY(), getZ(), pile);
            }
        }
        for (int i = 0; i < cadeaux.getContainerSize(); i++) {
            ItemStack pile = cadeaux.removeItemNoUpdate(i);
            if (!pile.isEmpty()) {
                Containers.dropItemStack(level(), getX(), getY(), getZ(), pile);
            }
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
            if (!pile.isEmpty()) {
                total.merge(pile.getHoverName().getString(), pile.getCount(), Integer::sum);
            }
        }
        if (total.isEmpty()) {
            return "vide";
        }
        return String.join(", ", total.entrySet().stream().limit(8)
                .map(e -> e.getValue() + " x " + e.getKey()).toList());
    }

    /** Rend ce qui est nommé dans le message ; sans précision, rend tout. */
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
            if (pile.isEmpty()) {
                continue;
            }
            tous.add(i);
            if (t.contains(pile.getHoverName().getString().toLowerCase(Locale.ROOT))) {
                nommes.add(i);
            }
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
            if (!pile.isEmpty()) {
                joueur.drop(pile, false); // inventaire plein : posé aux pieds
            }
        }
        sac.setChanged();
        getLookControl().setLookAt(joueur, 30.0F, 30.0F);
        swing(InteractionHand.MAIN_HAND);
        noter("tu viens de lui donner ce qu'il demandait");
    }

    /** Seuls les objets lancés par un joueur sont ramassés : on ne vole pas le butin des autres. */
    private boolean offert(ItemEntity objet) {
        return objet.isAlive() && objet.getOwner() instanceof Player && sac.canAddItem(objet.getItem())
                && (!estSukuna() || precieux(objet.getItem()));
    }

    private void ramasser() {
        for (ItemEntity objet : level().getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(1.2, 0.5, 1.2),
                o -> offert(o) && !o.hasPickUpDelay())) {
            ItemStack pile = objet.getItem();
            int avant = pile.getCount();
            UUID donneur = objet.getOwner() == null ? null : objet.getOwner().getUUID();
            ItemStack reste = sac.addItem(pile.copy());
            take(objet, avant - reste.getCount());
            if (reste.isEmpty()) {
                objet.discard();
            } else {
                objet.setItem(reste);
            }
            if (estSukuna() && donneur != null) {
                faveurs = Math.min(3, faveurs + 1);
                demandeur = donneur;
                terminer("il vient de te faire un cadeau de valeur : tu acceptes sa prochaine demande",
                        "a accepté un cadeau.");
            }
        }
    }

    // ---------- Les ordres ----------

    /** Abandonne la tâche en cours (attaque ou minage). */
    public void abandonner() {
        proie = null;
        chasse = false;
        terreAMiner = 0;
        getNavigation().stop();
    }

    /** Cherche quoi attaquer : ce qui est nommé, sinon ce que le joueur regarde, sinon un monstre, sinon le plus proche. */
    public void attaquer(ServerPlayer joueur, String texte) {
        abandonner();
        demandeur = joueur.getUUID();
        Mob choix = choisirCible(joueur, texte);
        if (choix == null) {
            noter("il n'y a rien à attaquer près de vous");
        } else {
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

    /** Jamais les autres PNJ, les villageois, les animaux apprivoisés ou nommés. */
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

    /** Une tâche est finie (ou ratée) : le PNJ le dira dès qu'il aura la parole. */
    private void terminer(String pourLui, String pourLeSalon) {
        noter(pourLui);
        compteRendu = getName().getString() + " " + pourLeSalon;
        essaisCompteRendu = 0;
    }

    /** Ce que le PNJ fait réellement, pour qu'il n'invente pas. */
    public String etat() {
        String action;
        if (proie != null) {
            action = "tu es en train d'attaquer " + proie.getName().getString() + ", qui n'est pas encore mort";
        } else if (terreAMiner > 0) {
            action = "tu es en train de miner de la terre (" + (TERRE_VOULUE - terreAMiner) + " blocs sur " + TERRE_VOULUE + ")";
        } else if (suit != null) {
            action = "tu suis le joueur";
        } else if (reste) {
            action = "tu restes sur place";
        } else if (estSukuna()) {
            action = "tu fais ta propre aventure, sans suivre personne";
        } else {
            action = "tu ne fais aucune action";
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

    // ---------- Les caractères ----------

    private boolean estFemme() {
        return perso.equals("femme");
    }

    private boolean estSukuna() {
        return perso.equals("sukuna");
    }

    /** Sukuna n'obéit que pour un bon combat ou après un cadeau. Les autres écoutent toujours. */
    public boolean obeit(ServerPlayer joueur, String texte, int ordre, boolean attaque, boolean rends) {
        if (!estSukuna()) {
            return true;
        }
        if (!rends) {
            if (attaque && choisirCible(joueur, texte) instanceof Enemy) {
                noter("tu acceptes : ça fera un bon combat");
                return true;
            }
            if (faveurs > 0) {
                faveurs--;
                if (ordre != 0) {
                    finOrdre = System.currentTimeMillis() + 120_000L;
                }
                noter("tu acceptes cette fois, parce qu'il t'a fait un cadeau");
                return true;
            }
        }
        noter("tu as refusé sa demande : tu ne lui obéis pas");
        return false;
    }

    /** Femme : elle suit d'elle-même, offre des fleurs et nourrit le joueur quand il a faim. */
    private void vieDeFemme() {
        if (!reste && suit == null) {
            Player proche = level().getNearestPlayer(this, 32);
            if (proche != null && !proche.isSpectator()) {
                suit = proche.getUUID();
            }
        }
        if (reste || proie != null || terreAMiner > 0 || suit == null
                || !(level().getPlayerByUUID(suit) instanceof ServerPlayer j)) {
            return;
        }
        long maintenant = System.currentTimeMillis();
        boolean faim = j.getFoodData().getFoodLevel() <= 14 && !j.isCreative();
        if (distanceToSqr(j) < 25 && hasLineOfSight(j)) {
            if (faim && maintenant >= prochainRepas) {
                ItemStack repas = prendre(cadeaux, NpcEntity::bonneNourriture, 3);
                if (repas.isEmpty()) {
                    repas = prendre(sac, NpcEntity::bonneNourriture, 3);
                }
                if (!repas.isEmpty()) {
                    offrir(j, repas);
                    prochainRepas = maintenant + 30_000L;
                    return;
                }
            }
            if (maintenant >= prochaineFleur) {
                ItemStack fleur = prendre(cadeaux, s -> !bonneNourriture(s), 1);
                if (!fleur.isEmpty()) {
                    offrir(j, fleur);
                    prochaineFleur = maintenant + 120_000L;
                    return;
                }
            }
        }
        if (faim && maintenant >= prochaineChasse && !contient(cadeaux, NpcEntity::bonneNourriture)
                && !contient(sac, NpcEntity::bonneNourriture)) {
            prochaineChasse = maintenant + 20_000L;
            Mob gibier = gibier();
            if (gibier != null) {
                proie = gibier;
                chasse = true;
                demandeur = j.getUUID();
            }
        }
    }

    /** Sukuna : il part de son côté et chasse ce qui lui plaît. */
    private void vieDeSukuna() {
        long maintenant = System.currentTimeMillis();
        if (finOrdre > 0 && maintenant > finOrdre) {
            finOrdre = 0;
            suit = null;
            reste = false;
            noter("tu en as assez d'obéir, tu repars faire tes affaires");
        }
        if (reste || proie != null || terreAMiner > 0 || maintenant < prochaineChasse) {
            return;
        }
        prochaineChasse = maintenant + 3_000L;
        Mob cible = level().getEntitiesOfClass(Mob.class, getBoundingBox().inflate(16, 6, 16),
                        m -> monstreAChasser(m) && hasLineOfSight(m))
                .stream().min(Comparator.comparingDouble((Mob m) -> distanceToSqr(m))).orElse(null);
        if (cible == null && suit == null && maintenant >= prochainGibier) {
            prochainGibier = maintenant + 60_000L;
            cible = gibier();
        }
        if (cible != null) {
            proie = cible;
            chasse = true;
        }
    }

    /** Un vrai monstre : on laisse les creepers et les créatures neutres tranquilles. */
    private boolean monstreAChasser(Mob m) {
        return m instanceof Enemy && !(m instanceof Creeper) && !(m instanceof NeutralMob)
                && !(m instanceof AbstractPiglin) && attaquable(m);
    }

    /** Un animal adulte à manger, seulement s'il en reste au moins deux autres (pour ne pas vider un enclos). */
    private Mob gibier() {
        List<Animal> animaux = level().getEntitiesOfClass(Animal.class, getBoundingBox().inflate(14, 5, 14),
                m -> (m instanceof Cow || m instanceof Pig || m instanceof Sheep) && !m.isBaby() && attaquable(m));
        return animaux.stream()
                .filter(m -> animaux.stream().filter(a -> a.getClass() == m.getClass()).count() >= 3)
                .min(Comparator.comparingDouble((Animal m) -> distanceToSqr(m))).orElse(null);
    }

    private void apresChasse(Mob mort) {
        if (estFemme()) {
            for (ItemEntity objet : level().getEntitiesOfClass(ItemEntity.class, mort.getBoundingBox().inflate(2),
                    o -> o.isAlive() && bonneNourriture(o.getItem()))) {
                ItemStack reste = cadeaux.addItem(objet.getItem().copy());
                if (reste.isEmpty()) {
                    objet.discard();
                } else {
                    objet.setItem(reste);
                }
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
        Vec3 vers = j.position().subtract(position()).normalize().scale(0.25);
        ItemEntity cadeau = new ItemEntity(level(), getX(), getY() + 1.2, getZ(), pile, vers.x, 0.2, vers.z);
        cadeau.setDefaultPickUpDelay();
        level().addFreshEntity(cadeau);
        getLookControl().setLookAt(j, 30.0F, 30.0F);
        swing(InteractionHand.MAIN_HAND);
        demandeur = j.getUUID();
        terminer("tu viens de lui offrir " + quoi + " sans qu'il demande",
                "vient d'offrir " + quoi + " à " + j.getGameProfile().getName() + ".");
    }

    private static boolean precieux(ItemStack s) {
        return s.is(Items.DIAMOND) || s.is(Items.EMERALD) || s.is(Items.GOLD_INGOT) || s.is(Items.NETHERITE_INGOT)
                || s.is(Items.GOLDEN_APPLE) || s.is(Items.DIAMOND_BLOCK) || s.is(Items.EMERALD_BLOCK);
    }

    /** Mangeable sans mauvais effet (et pas un trésor comme la pomme dorée). */
    private static boolean bonneNourriture(ItemStack s) {
        FoodProperties f = s.get(DataComponents.FOOD);
        return f != null && f.effects().isEmpty();
    }

    private static boolean contient(Container c, Predicate<ItemStack> voulu) {
        for (int i = 0; i < c.getContainerSize(); i++) {
            if (!c.getItem(i).isEmpty() && voulu.test(c.getItem(i))) {
                return true;
            }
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

    /** Petits gestes de joueur : s'accroupir pour saluer, sautiller de rire, donner un coup dans le vide. */
    public void faire(Geste g) {
        geste = g;
        gesteTicks = g == Geste.FRAPPER ? 1 : 24;
    }

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide() || !isAlive()) {
            return;
        }
        if (tickCount % 5 == 0) {
            ramasser();
        }
        if (tickCount % 20 == 0) {
            if (estFemme()) {
                vieDeFemme();
            } else if (estSukuna()) {
                vieDeSukuna();
            }
        }
        if (compteRendu != null && tickCount % 20 == 0) {
            envoyerCompteRendu();
        }
        if (gesteTicks <= 0) {
            return;
        }
        gesteTicks--;
        switch (geste) {
            case SALUER -> setPose(gesteTicks > 0 && (gesteTicks / 4) % 2 == 1 ? Pose.CROUCHING : Pose.STANDING);
            case RIRE -> {
                if (gesteTicks % 10 == 0) {
                    getJumpControl().jump();
                }
            }
            case FRAPPER -> swing(InteractionHand.MAIN_HAND);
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
        tag.put("Sac", sac.createTag(level().registryAccess()));
        tag.put("Cadeaux", cadeaux.createTag(level().registryAccess()));
        tag.putInt("Faveurs", faveurs);
        tag.putBoolean("Reste", reste);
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
        sac.fromTag(tag.getList("Sac", 10), level().registryAccess());
        reste = tag.getBoolean("Reste");
        suit = tag.hasUUID("Suit") ? tag.getUUID("Suit") : null;
        cadeaux.fromTag(tag.getList("Cadeaux", 10), level().registryAccess());
        faveurs = tag.getInt("Faveurs");
        if (estSukuna()) { // il repart libre à chaque partie
            suit = null;
            reste = false;
        }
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
            return cible != null && distanceToSqr(cible) > 16;
        }

        @Override
        public void start() {
            recalcul = 0;
        }

        @Override
        public void tick() {
            getLookControl().setLookAt(cible, 30.0F, 30.0F);
            // Trop loin : il rejoint, comme un ami qui ferait /tp
            if (distanceToSqr(cible) > 32 * 32 && cible.onGround()) {
                teleportTo(cible.getX(), cible.getY(), cible.getZ());
                getNavigation().stop();
                return;
            }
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

    /** Attaque demandée par le joueur. */
    private class AttaquerGoal extends Goal {
        private int recharge;
        private int duree;
        private Mob visee;

        AttaquerGoal() {
            setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            return proie != null;
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void start() {
            setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
            setDropChance(EquipmentSlot.MAINHAND, 0.0F);
            visee = null;
        }

        @Override
        public void tick() {
            if (proie == null) {
                return;
            }
            if (proie != visee) {
                visee = proie;
                duree = 0;
                recharge = 0;
            }
            String nom = proie.getName().getString();
            if (!proie.isAlive()) {
                Mob mort = proie;
                proie = null;
                if (chasse) {
                    chasse = false;
                    apresChasse(mort);
                } else {
                    terminer("tu viens de tuer " + nom, "vient de tuer " + nom + ".");
                }
                return;
            }
            if (++duree > 20 * 20 || distanceToSqr(proie) > 32 * 32) {
                proie = null;
                if (!chasse) {
                    terminer("tu n'as pas réussi à tuer " + nom, "n'a pas réussi à tuer " + nom + ".");
                }
                chasse = false;
                return;
            }
            getLookControl().setLookAt(proie, 30.0F, 30.0F);
            if (duree % 5 == 1) {
                getNavigation().moveTo(proie, 1.3);
            }
            if (--recharge <= 0 && distanceToSqr(proie) < 7) {
                recharge = 15;
                swing(InteractionHand.MAIN_HAND);
                doHurtTarget(proie);
            }
        }

        @Override
        public void stop() {
            setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            getNavigation().stop();
        }
    }

    /** Mine quelques blocs de terre en surface, sans creuser sous les pieds de personne. */
    private class MinerGoal extends Goal {
        private BlockPos bloc;
        private int duree;
        private int coups;
        private final Set<BlockPos> rates = new HashSet<>();

        MinerGoal() {
            setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            return terreAMiner > 0;
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void start() {
            bloc = null;
            rates.clear();
        }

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
            BlockPos moi = blockPosition();
            BlockPos meilleur = null;
            for (BlockPos p : BlockPos.betweenClosed(moi.offset(-6, -1, -6), moi.offset(6, 1, 6))) {
                if (bonBloc(p) && (meilleur == null || p.distSqr(moi) < meilleur.distSqr(moi))) {
                    meilleur = p.immutable();
                }
            }
            return meilleur;
        }

        @Override
        public void tick() {
            if (terreAMiner <= 0) {
                return;
            }
            Player j = demandeur == null ? null : level().getPlayerByUUID(demandeur);
            if (j == null || distanceToSqr(j) > 24 * 24) {
                terreAMiner = 0; // le joueur est parti : on arrête
                return;
            }
            if (bloc == null || !bonBloc(bloc)) {
                oublierBloc();
                bloc = chercher();
                duree = 0;
                if (bloc == null) {
                    int pris = TERRE_VOULUE - terreAMiner;
                    terreAMiner = 0;
                    terminer("tu n'as plus trouvé de terre ici, tu as miné " + pris + " blocs",
                            "ne trouve plus de terre ici (" + pris + " blocs minés).");
                    return;
                }
            }
            getLookControl().setLookAt(bloc.getX() + 0.5, bloc.getY() + 0.5, bloc.getZ() + 0.5);
            if (distanceToSqr(Vec3.atCenterOf(bloc)) > 9) {
                if (duree++ % 10 == 0) {
                    getNavigation().moveTo(bloc.getX() + 0.5, bloc.getY() + 1, bloc.getZ() + 0.5, 1.0);
                }
                if (duree > 100) {
                    rates.add(bloc);
                    oublierBloc();
                }
                return;
            }
            getNavigation().stop();
            coups++;
            if (coups % 4 == 1) {
                swing(InteractionHand.MAIN_HAND);
            }
            level().destroyBlockProgress(getId(), bloc, Math.min(9, coups * 10 / 15));
            if (coups < 15) {
                return;
            }
            ServerLevel monde = (ServerLevel) level();
            for (ItemStack butin : Block.getDrops(monde.getBlockState(bloc), monde, bloc, null)) {
                ItemStack surplus = sac.addItem(butin);
                if (!surplus.isEmpty()) {
                    Block.popResource(monde, bloc, surplus);
                }
            }
            monde.destroyBlock(bloc, false);
            oublierBloc();
            if (--terreAMiner == 0) {
                terminer("tu viens de finir de miner " + TERRE_VOULUE + " blocs de terre, ils sont dans ton sac",
                        "a fini de miner " + TERRE_VOULUE + " blocs de terre.");
            }
        }

        private void oublierBloc() {
            if (bloc != null) {
                level().destroyBlockProgress(getId(), bloc, -1);
            }
            bloc = null;
            coups = 0;
            duree = 0;
        }

        @Override
        public void stop() {
            oublierBloc();
            getNavigation().stop();
        }
    }

    /** Va chercher ce qu'un joueur lui a lancé. */
    private class RamasserGoal extends Goal {
        private ItemEntity objet;
        private int duree;
        private int attente;

        RamasserGoal() {
            setFlags(EnumSet.of(Goal.Flag.MOVE));
        }

        @Override
        public boolean canUse() {
            if (reste || --attente > 0) {
                return false;
            }
            attente = 5;
            objet = level().getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(6, 2, 6), NpcEntity.this::offert)
                    .stream().findFirst().orElse(null);
            return objet != null;
        }

        @Override
        public boolean canContinueToUse() {
            return !reste && objet != null && offert(objet) && duree < 100;
        }

        @Override
        public void start() {
            duree = 0;
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void tick() {
            if (duree++ % 10 == 0) {
                getNavigation().moveTo(objet, 1.0);
            }
        }

        @Override
        public void stop() {
            objet = null;
        }
    }

    /** Femme : va cueillir une fleur près du joueur, quand elle n'en a plus à offrir. */
    private class CueillirGoal extends Goal {
        private BlockPos fleur;
        private int duree;
        private int attente;

        CueillirGoal() {
            setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            if (!estFemme() || reste || proie != null || --attente > 0) {
                return false;
            }
            attente = 100;
            Player j = suit == null ? null : level().getPlayerByUUID(suit);
            if (j == null || distanceToSqr(j) > 100 || System.currentTimeMillis() < prochaineFleur
                    || contient(cadeaux, s -> !bonneNourriture(s))) {
                return false;
            }
            fleur = null;
            for (BlockPos p : BlockPos.betweenClosed(blockPosition().offset(-8, -2, -8), blockPosition().offset(8, 2, 8))) {
                if (estFleur(p) && (fleur == null || p.distSqr(blockPosition()) < fleur.distSqr(blockPosition()))) {
                    fleur = p.immutable();
                }
            }
            return fleur != null;
        }

        private boolean estFleur(BlockPos p) {
            BlockState etat = level().getBlockState(p);
            return etat.is(BlockTags.SMALL_FLOWERS) && !etat.is(Blocks.WITHER_ROSE);
        }

        @Override
        public boolean canContinueToUse() {
            return fleur != null && !reste && proie == null && duree < 160 && estFleur(fleur);
        }

        @Override
        public void start() {
            duree = 0;
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void tick() {
            if (fleur == null || !estFleur(fleur)) {
                return;
            }
            getLookControl().setLookAt(fleur.getX() + 0.5, fleur.getY() + 0.3, fleur.getZ() + 0.5);
            if (duree++ % 10 == 0) {
                getNavigation().moveTo(fleur.getX() + 0.5, fleur.getY(), fleur.getZ() + 0.5, 1.0);
            }
            if (distanceToSqr(Vec3.atCenterOf(fleur)) < 4) {
                cadeaux.addItem(new ItemStack(level().getBlockState(fleur).getBlock()));
                swing(InteractionHand.MAIN_HAND);
                level().destroyBlock(fleur, false);
                fleur = null;
            }
        }

        @Override
        public void stop() {
            fleur = null;
            getNavigation().stop();
        }
    }

    /** Sukuna : explore de son côté, sans s'éloigner au point que le jeu l'arrête. */
    private class AventureGoal extends Goal {
        private Vec3 but;
        private int attente;

        AventureGoal() {
            setFlags(EnumSet.of(Goal.Flag.MOVE));
        }

        @Override
        public boolean canUse() {
            if (!estSukuna() || suit != null || reste || proie != null || --attente > 0) {
                return false;
            }
            attente = 30;
            Player j = level().getNearestPlayer(NpcEntity.this, -1);
            if (j != null && distanceToSqr(j) > 80 * 80 && j.onGround()) {
                teleportTo(j.getX(), j.getY(), j.getZ());
                return false;
            }
            but = j != null && distanceToSqr(j) > 36 * 36
                    ? DefaultRandomPos.getPosTowards(NpcEntity.this, 16, 7, j.position(), Math.PI / 2)
                    : DefaultRandomPos.getPos(NpcEntity.this, 16, 6);
            return but != null;
        }

        @Override
        public boolean canContinueToUse() {
            return suit == null && !reste && proie == null && !getNavigation().isDone();
        }

        @Override
        public void start() {
            getNavigation().moveTo(but.x, but.y, but.z, 0.9);
        }

        @Override
        public void stop() {
            getNavigation().stop();
        }
    }

    /** Aide contre un monstre qui s'en prend à un joueur proche. Les creepers sont laissés tranquilles. */
    private class DefendreGoal extends Goal {
        private Mob ennemi;
        private int recharge;
        private int attente;

        DefendreGoal() {
            setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        @Override
        public boolean canUse() {
            if (reste || --attente > 0) {
                return false;
            }
            attente = 5;
            ennemi = level().getEntitiesOfClass(Mob.class, getBoundingBox().inflate(10),
                            m -> m.isAlive() && m instanceof Enemy && !(m instanceof Creeper)
                                    && (m.getTarget() instanceof Player
                                            || estFemme() && monstreAChasser(m) && hasLineOfSight(m)))
                    .stream().findFirst().orElse(null);
            return ennemi != null;
        }

        @Override
        public boolean canContinueToUse() {
            return !reste && ennemi != null && ennemi.isAlive() && distanceToSqr(ennemi) < 16 * 16;
        }

        @Override
        public void start() {
            setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
            setDropChance(EquipmentSlot.MAINHAND, 0.0F);
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void tick() {
            getLookControl().setLookAt(ennemi, 30.0F, 30.0F);
            if (tickCount % 5 == 0) {
                getNavigation().moveTo(ennemi, 1.15);
            }
            if (--recharge <= 0 && distanceToSqr(ennemi) < 7) {
                recharge = 15;
                swing(InteractionHand.MAIN_HAND);
                doHurtTarget(ennemi);
            }
        }

        @Override
        public void stop() {
            setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            getNavigation().stop();
            ennemi = null;
        }
    }

    /** Fait quelques pas quand un joueur est tout près, sans partir à l'aventure tout seul. */
    private class BaladeGoal extends WaterAvoidingRandomStrollGoal {
        BaladeGoal() {
            super(NpcEntity.this, 0.6);
        }

        @Override
        public boolean canUse() {
            return !reste && suit == null && level().getNearestPlayer(NpcEntity.this, 6.0) != null && super.canUse();
        }
    }
}
