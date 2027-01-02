package net.bobinski.portfolio.api.domain.service

import java.math.BigDecimal
import java.math.RoundingMode
import net.bobinski.portfolio.api.domain.model.AssetClass
import net.bobinski.portfolio.api.domain.model.PortfolioTarget
import net.bobinski.portfolio.api.domain.repository.PortfolioTargetRepository

class PortfolioAllocationService(
    private val portfolioTargetRepository: PortfolioTargetRepository,
    private val portfolioReadModelService: PortfolioReadModelService,
    private val rebalancingSettingsService: PortfolioRebalancingSettingsService
) {
    suspend fun summary(): PortfolioAllocationSummary = computeSummary(loadContext())

    suspend fun summary(overview: PortfolioOverview): PortfolioAllocationSummary =
        computeSummary(loadContext(overview))

    private fun computeSummary(context: AllocationContext): PortfolioAllocationSummary {
        return buildSummary(
            inputs = SummaryInputs(
                asOf = context.overview.asOf,
                valuationState = context.overview.valuationState,
                currentValues = context.currentValues,
                totalCurrentValue = context.totalCurrentValue,
                targets = context.targets,
                targetsByAssetClass = context.targetsByAssetClass,
                toleranceBandPctPoints = context.settings.toleranceBandPctPoints,
                rebalancingMode = context.settings.mode,
                availableCash = context.currentValues.getValue(AssetClass.CASH)
            )
        )
    }

    suspend fun contributionPlan(
        amountPln: BigDecimal,
        equitiesTargetWeightPct: BigDecimal? = null
    ): PortfolioContributionPlan {
        val normalizedAmount = amountPln.money()
        require(normalizedAmount > BigDecimal.ZERO) { "Contribution amount must be greater than zero." }

        val context = loadContext()
        require(context.targets.isNotEmpty()) { "Configure target allocation before calculating a contribution plan." }
        val effectiveTargets = effectiveTargets(
            context = context,
            equitiesTargetWeightPct = equitiesTargetWeightPct
        )
        val currentSummary = buildSummary(
            inputs = SummaryInputs(
                asOf = context.overview.asOf,
                valuationState = context.overview.valuationState,
                currentValues = context.currentValues,
                totalCurrentValue = context.totalCurrentValue,
                targets = effectiveTargets.targets,
                targetsByAssetClass = effectiveTargets.targetsByAssetClass,
                toleranceBandPctPoints = context.settings.toleranceBandPctPoints,
                rebalancingMode = context.settings.mode,
                availableCash = context.currentValues.getValue(AssetClass.CASH)
            )
        )

        val contributionByAssetClass = buildContributionPlan(
            currentValues = context.currentValues,
            targetsByAssetClass = effectiveTargets.targetsByAssetClass,
            totalCurrentValue = context.totalCurrentValue,
            contributionAmountPln = normalizedAmount
        )
        val projectedSummary = projectedSummary(
            context = context,
            effectiveTargets = effectiveTargets,
            contributionAmountPln = normalizedAmount,
            contributionByAssetClass = contributionByAssetClass
        )
        val minimalContributionToTolerancePln = minimalContributionToTolerance(
            context = context,
            effectiveTargets = effectiveTargets,
            currentSummary = currentSummary
        )
        val scenarios = scenarioAmounts(
            requestedAmountPln = normalizedAmount,
            minimalContributionToTolerancePln = minimalContributionToTolerancePln
        ).map { scenarioAmount ->
            contributionScenario(
                context = context,
                effectiveTargets = effectiveTargets,
                contributionAmountPln = scenarioAmount
            )
        }

        return PortfolioContributionPlan(
            amountPln = normalizedAmount,
            targetMix = PortfolioContributionPlanTargetMix(
                equitiesTargetWeightPct = effectiveTargets.targetsByAssetClass[AssetClass.EQUITIES]?.targetWeight?.multiply(HUNDRED)?.scalePercent(),
                bondsTargetWeightPct = effectiveTargets.targetsByAssetClass[AssetClass.BONDS]?.targetWeight?.multiply(HUNDRED)?.scalePercent(),
                cashTargetWeightPct = effectiveTargets.targetsByAssetClass[AssetClass.CASH]?.targetWeight?.multiply(HUNDRED)?.scalePercent(),
                overridden = equitiesTargetWeightPct != null
            ),
            projected = projectedSummary,
            minimalContributionToTolerancePln = minimalContributionToTolerancePln,
            scenarios = scenarios,
            buckets = projectedSummary.buckets.map { bucket ->
                PortfolioContributionPlanBucket(
                    assetClass = bucket.assetClass,
                    plannedContributionPln = contributionByAssetClass[bucket.assetClass]?.money() ?: BigDecimal.ZERO.money(),
                    projectedValuePln = bucket.currentValuePln,
                    projectedWeightPct = bucket.currentWeightPct,
                    projectedDriftPctPoints = bucket.driftPctPoints,
                    projectedGapValuePln = bucket.gapValuePln,
                    projectedStatus = bucket.status
                )
            }
        )
    }

    suspend fun manualContributionPreview(
        contributionsByAssetClass: Map<AssetClass, BigDecimal>
    ): PortfolioManualContributionPreview {
        require(contributionsByAssetClass.values.all { it.signum() >= 0 && it.stripTrailingZeros().scale() <= 2 }) {
            "Manual contributions must be non-negative with at most two decimal places."
        }
        val normalizedContributions = ASSET_CLASSES.associateWith { assetClass ->
            contributionsByAssetClass[assetClass]?.money() ?: BigDecimal.ZERO.money()
        }

        val totalContributionAmount = normalizedContributions.values
            .fold(BigDecimal.ZERO) { total, amount -> total.add(amount) }
            .money()
        require(totalContributionAmount > BigDecimal.ZERO) {
            "Contribution amount must be greater than zero."
        }

        val context = loadContext()
        require(context.targets.isNotEmpty()) { "Configure target allocation before previewing a contribution." }
        val projectedSummary = projectedSummary(
            context = context,
            effectiveTargets = EffectiveTargets(
                targets = context.targets,
                targetsByAssetClass = context.targetsByAssetClass
            ),
            contributionAmountPln = totalContributionAmount,
            contributionByAssetClass = normalizedContributions
        )

        return PortfolioManualContributionPreview(
            amountPln = totalContributionAmount,
            projected = projectedSummary,
            buckets = projectedSummary.buckets.map { bucket ->
                PortfolioContributionPlanBucket(
                    assetClass = bucket.assetClass,
                    plannedContributionPln = normalizedContributions[bucket.assetClass] ?: BigDecimal.ZERO.money(),
                    projectedValuePln = bucket.currentValuePln,
                    projectedWeightPct = bucket.currentWeightPct,
                    projectedDriftPctPoints = bucket.driftPctPoints,
                    projectedGapValuePln = bucket.gapValuePln,
                    projectedStatus = bucket.status
                )
            }
        )
    }

    private fun effectiveTargets(
        context: AllocationContext,
        equitiesTargetWeightPct: BigDecimal?
    ): EffectiveTargets {
        if (equitiesTargetWeightPct == null) {
            return EffectiveTargets(
                targets = context.targets,
                targetsByAssetClass = context.targetsByAssetClass
            )
        }

        val equitiesTarget = context.targetsByAssetClass[AssetClass.EQUITIES]
            ?: throw IllegalArgumentException("Equity target must be configured before simulating an alternative target mix.")
        val bondsTarget = context.targetsByAssetClass[AssetClass.BONDS]
            ?: throw IllegalArgumentException("Bond target must be configured before simulating an alternative target mix.")
        val cashTargetWeight = context.targetsByAssetClass[AssetClass.CASH]?.targetWeight ?: BigDecimal.ZERO
        val normalizedEquitiesWeight = equitiesTargetWeightPct
            .divide(HUNDRED, 8, RoundingMode.HALF_UP)
        val investableWeight = BigDecimal.ONE.subtract(cashTargetWeight)

        require(normalizedEquitiesWeight >= BigDecimal.ZERO && normalizedEquitiesWeight <= investableWeight) {
            "Equity target override must fit within the configured investable target mix."
        }

        val normalizedBondsWeight = investableWeight.subtract(normalizedEquitiesWeight)
        val overriddenTargets = context.targets.map { target ->
            when (target.assetClass) {
                AssetClass.EQUITIES -> equitiesTarget.copy(targetWeight = normalizedEquitiesWeight)
                AssetClass.BONDS -> bondsTarget.copy(targetWeight = normalizedBondsWeight)
                else -> target
            }
        }

        return EffectiveTargets(
            targets = overriddenTargets,
            targetsByAssetClass = overriddenTargets.associateBy(PortfolioTarget::assetClass)
        )
    }

    private fun buildBucketInputs(
        currentValues: Map<AssetClass, BigDecimal>,
        targetsByAssetClass: Map<AssetClass, PortfolioTarget>,
        totalCurrentValue: BigDecimal,
        toleranceBandPctPoints: BigDecimal
    ): List<AllocationBucketInput> = ASSET_CLASSES.map { assetClass ->
        val currentValue = currentValues.getValue(assetClass)
        val target = targetsByAssetClass[assetClass]
        val currentWeightPct = if (totalCurrentValue.signum() == 0) {
            BigDecimal.ZERO
        } else {
            currentValue
                .divide(totalCurrentValue, 8, RoundingMode.HALF_UP)
                .multiply(HUNDRED)
        }.scalePercent()
        val targetWeight = target?.targetWeight
        val targetWeightPct = targetWeight?.multiply(HUNDRED)?.scalePercent()
        val rawTargetValue = targetWeight?.let { totalCurrentValue.multiply(it) }
        val targetValue = rawTargetValue?.money()
        val rawGapValue = rawTargetValue?.subtract(currentValue)
        val gapValue = rawGapValue?.money()
        val driftPctPoints = targetWeightPct?.let { currentWeightPct.subtract(it).scalePercent() }
        val withinTolerance = driftPctPoints != null && driftPctPoints.abs() <= toleranceBandPctPoints
        AllocationBucketInput(
            assetClass = assetClass,
            currentValuePln = currentValue.money(),
            currentWeightPct = currentWeightPct,
            targetWeightPct = targetWeightPct,
            targetValuePln = targetValue,
            driftPctPoints = driftPctPoints,
            gapValuePln = gapValue,
            contributionToTargetPln = contributionToTarget(rawGapValue, targetWeight),
            toleranceLowerPct = targetWeightPct?.subtract(toleranceBandPctPoints)?.max(BigDecimal.ZERO)?.scalePercent(),
            toleranceUpperPct = targetWeightPct?.add(toleranceBandPctPoints)?.min(HUNDRED)?.scalePercent(),
            withinTolerance = withinTolerance,
            outsideToleranceGapValuePln = if (gapValue == null || withinTolerance) BigDecimal.ZERO else gapValue,
            rebalanceAction = when {
                target == null || gapValue == null -> AllocationBucketAction.UNCONFIGURED
                withinTolerance -> AllocationBucketAction.HOLD
                gapValue > BigDecimal("0.01") -> AllocationBucketAction.BUY
                gapValue < BigDecimal("-0.01") -> AllocationBucketAction.SELL
                else -> AllocationBucketAction.HOLD
            }
        )
    }

    private fun contributionToTarget(
        rawGapValue: BigDecimal?,
        targetWeight: BigDecimal?
    ): BigDecimal? {
        if (rawGapValue == null || targetWeight == null || rawGapValue <= BigDecimal.ZERO) {
            return null
        }
        if (targetWeight <= BigDecimal.ZERO || targetWeight >= BigDecimal.ONE) {
            return null
        }

        return rawGapValue
            .divide(BigDecimal.ONE.subtract(targetWeight), 8, RoundingMode.HALF_UP)
            .money()
    }

    private suspend fun loadContext(): AllocationContext {
        return loadContext(portfolioReadModelService.overview())
    }

    private suspend fun loadContext(overview: PortfolioOverview): AllocationContext {
        val targets = portfolioTargetRepository.listPhases()
            .lastOrNull { phase -> !phase.effectiveFrom.isAfter(overview.asOf) }
            ?.targets
            .orEmpty()
        return AllocationContext(
            overview = overview,
            targets = targets,
            targetsByAssetClass = targets.associateBy(PortfolioTarget::assetClass),
            settings = rebalancingSettingsService.settings(),
            currentValues = mapOf(
                AssetClass.EQUITIES to overview.equityCurrentValuePln.money(),
                AssetClass.BONDS to overview.bondCurrentValuePln.money(),
                AssetClass.CASH to overview.cashCurrentValuePln.money()
            ),
            totalCurrentValue = overview.totalCurrentValuePln.money()
        )
    }

    private fun buildSummary(inputs: SummaryInputs): PortfolioAllocationSummary {
        val targetWeightSum = inputs.targets.fold(BigDecimal.ZERO) { total, target ->
            total.add(target.targetWeight)
        }.multiply(HUNDRED).scalePercent()
        val bucketInputs = buildBucketInputs(
            currentValues = inputs.currentValues,
            targetsByAssetClass = inputs.targetsByAssetClass,
            totalCurrentValue = inputs.totalCurrentValue,
            toleranceBandPctPoints = inputs.toleranceBandPctPoints
        )
        val summaryMetrics = summarizeBuckets(
            bucketInputs = bucketInputs,
            toleranceBandPctPoints = inputs.toleranceBandPctPoints
        )
        val recommendedAction = determineRecommendedAction(inputs, summaryMetrics)

        return PortfolioAllocationSummary(
            asOf = inputs.asOf,
            valuationState = inputs.valuationState,
            configured = inputs.targets.isNotEmpty(),
            toleranceBandPctPoints = inputs.toleranceBandPctPoints,
            rebalancingMode = inputs.rebalancingMode,
            targetWeightSumPct = targetWeightSum,
            totalCurrentValuePln = inputs.totalCurrentValue.money(),
            availableCashPln = inputs.availableCash.money(),
            breachedBucketCount = summaryMetrics.breachedBucketCount,
            largestBandBreachPctPoints = summaryMetrics.largestBandBreachPctPoints,
            recommendedAction = recommendedAction,
            recommendedAssetClass = summaryMetrics.contributionTarget?.assetClass,
            recommendedContributionPln = suggestedContribution(
                gapValue = summaryMetrics.contributionTarget?.outsideToleranceGapValuePln,
                positiveGapSum = summaryMetrics.positiveGapSum,
                availableCash = inputs.availableCash
            ),
            remainingContributionGapPln = summaryMetrics.positiveGapSum.subtract(inputs.availableCash).max(BigDecimal.ZERO).money(),
            fullRebalanceBuyAmountPln = summaryMetrics.positiveGapSum,
            fullRebalanceSellAmountPln = summaryMetrics.negativeGapSum,
            requiresSelling = summaryMetrics.negativeGapSum > BigDecimal.ZERO && summaryMetrics.positiveGapSum > inputs.availableCash,
            buckets = bucketInputs.map { bucket ->
                bucket.toSummaryBucket(
                    positiveGapSum = summaryMetrics.positiveGapSum,
                    availableCash = inputs.availableCash
                )
            }
        )
    }

    private fun summarizeBuckets(
        bucketInputs: List<AllocationBucketInput>,
        toleranceBandPctPoints: BigDecimal
    ): SummaryMetrics {
        val positiveGaps = bucketInputs.filter { it.outsideToleranceGapValuePln > BigDecimal.ZERO }
        val negativeGaps = bucketInputs.filter { it.outsideToleranceGapValuePln < BigDecimal.ZERO }
        return SummaryMetrics(
            positiveGapSum = positiveGaps
                .fold(BigDecimal.ZERO) { total, bucket -> total.add(bucket.outsideToleranceGapValuePln) }
                .money(),
            negativeGapSum = negativeGaps
                .fold(BigDecimal.ZERO) { total, bucket -> total.add(bucket.outsideToleranceGapValuePln.abs()) }
                .money(),
            breachedBucketCount = bucketInputs.count { !it.withinTolerance && it.targetWeightPct != null },
            largestBandBreachPctPoints = bucketInputs
                .mapNotNull { bucket ->
                    bucket.driftPctPoints?.abs()?.subtract(toleranceBandPctPoints)?.takeIf { it > BigDecimal.ZERO }?.scalePercent()
                }
                .maxOrNull(),
            contributionTarget = positiveGaps.maxByOrNull { it.outsideToleranceGapValuePln }
        )
    }

    private fun determineRecommendedAction(
        inputs: SummaryInputs,
        summaryMetrics: SummaryMetrics
    ): PortfolioAllocationAction {
        val deployableThreshold = inputs.totalCurrentValue.multiply(DEPLOY_CASH_THRESHOLD_RATIO).money()
        val cashIsDeployable = inputs.availableCash >= deployableThreshold && inputs.availableCash.signum() > 0
        return when {
            inputs.targets.isEmpty() -> PortfolioAllocationAction.UNCONFIGURED
            summaryMetrics.breachedBucketCount == 0 -> PortfolioAllocationAction.WITHIN_TOLERANCE
            summaryMetrics.positiveGapSum.signum() > 0 && cashIsDeployable -> PortfolioAllocationAction.DEPLOY_EXISTING_CASH
            inputs.rebalancingMode == RebalancingMode.ALLOW_TRIMS && summaryMetrics.negativeGapSum.signum() > 0 -> PortfolioAllocationAction.FULL_REBALANCE
            else -> PortfolioAllocationAction.WAIT_FOR_NEXT_CONTRIBUTION
        }
    }

    private fun buildContributionPlan(
        currentValues: Map<AssetClass, BigDecimal>,
        targetsByAssetClass: Map<AssetClass, PortfolioTarget>,
        totalCurrentValue: BigDecimal,
        contributionAmountPln: BigDecimal
    ): Map<AssetClass, BigDecimal> {
        val projectedTotalValue = totalCurrentValue
            .add(contributionAmountPln)
            .money()
        val projectedUnderweightGaps = linkedMapOf<AssetClass, BigDecimal>()
        ASSET_CLASSES.forEach { assetClass ->
            val targetWeight = targetsByAssetClass[assetClass]?.targetWeight ?: return@forEach
            val gap = projectedTotalValue
                .multiply(targetWeight)
                .subtract(currentValues.getValue(assetClass))
                .money()
            if (gap > BigDecimal.ZERO) {
                projectedUnderweightGaps[assetClass] = gap
            }
        }
        val projectedGapAllocation = distributeAmount(contributionAmountPln, projectedUnderweightGaps)

        return ASSET_CLASSES.associateWith { assetClass ->
            projectedGapAllocation.getOrDefault(assetClass, BigDecimal.ZERO)
                .money()
        }
    }

    private fun projectedSummary(
        context: AllocationContext,
        effectiveTargets: EffectiveTargets,
        contributionAmountPln: BigDecimal,
        contributionByAssetClass: Map<AssetClass, BigDecimal>
    ): PortfolioAllocationSummary {
        val projectedValues = ASSET_CLASSES.associateWith { assetClass ->
            context.currentValues.getValue(assetClass)
                .add(contributionByAssetClass[assetClass] ?: BigDecimal.ZERO)
                .money()
        }

        return buildSummary(
            inputs = SummaryInputs(
                asOf = context.overview.asOf,
                valuationState = context.overview.valuationState,
                currentValues = projectedValues,
                totalCurrentValue = context.totalCurrentValue.add(contributionAmountPln).money(),
                targets = effectiveTargets.targets,
                targetsByAssetClass = effectiveTargets.targetsByAssetClass,
                toleranceBandPctPoints = context.settings.toleranceBandPctPoints,
                rebalancingMode = context.settings.mode,
                availableCash = projectedValues.getValue(AssetClass.CASH)
            )
        )
    }

    private fun contributionScenario(
        context: AllocationContext,
        effectiveTargets: EffectiveTargets,
        contributionAmountPln: BigDecimal
    ): PortfolioContributionPlanScenario {
        val contributionByAssetClass = buildContributionPlan(
            currentValues = context.currentValues,
            targetsByAssetClass = effectiveTargets.targetsByAssetClass,
            totalCurrentValue = context.totalCurrentValue,
            contributionAmountPln = contributionAmountPln
        )
        val projected = projectedSummary(
            context = context,
            effectiveTargets = effectiveTargets,
            contributionAmountPln = contributionAmountPln,
            contributionByAssetClass = contributionByAssetClass
        )

        return PortfolioContributionPlanScenario(
            amountPln = contributionAmountPln,
            withinTolerance = projected.breachedBucketCount == 0,
            breachedBucketCount = projected.breachedBucketCount,
            remainingContributionGapPln = projected.remainingContributionGapPln,
            projectedAction = projected.recommendedAction,
            buckets = ASSET_CLASSES.map { assetClass ->
                PortfolioContributionPlanScenarioBucket(
                    assetClass = assetClass,
                    plannedContributionPln = contributionByAssetClass[assetClass] ?: BigDecimal.ZERO.money(),
                    projectedWeightPct = projected.buckets.first { it.assetClass == assetClass }.currentWeightPct,
                    projectedDriftPctPoints = projected.buckets.first { it.assetClass == assetClass }.driftPctPoints,
                    projectedStatus = projected.buckets.first { it.assetClass == assetClass }.status
                )
            }
        )
    }

    private fun minimalContributionToTolerance(
        context: AllocationContext,
        effectiveTargets: EffectiveTargets,
        currentSummary: PortfolioAllocationSummary
    ): BigDecimal? {
        if (currentSummary.breachedBucketCount == 0) {
            return BigDecimal.ZERO.money()
        }

        val initialHighCents = maxOf(
            currentSummary.fullRebalanceBuyAmountPln.toCents(),
            currentSummary.remainingContributionGapPln.toCents(),
            10_000L
        )
        var highCents = initialHighCents
        var highAmount = highCents.toMoney()

        repeat(24) {
            if (wouldBeWithinTolerance(context, effectiveTargets, highAmount)) {
                return@repeat
            }
            highCents *= 2
            highAmount = highCents.toMoney()
        }

        if (!wouldBeWithinTolerance(context, effectiveTargets, highAmount)) {
            return null
        }

        var lowCents = 0L
        while (lowCents + 1 < highCents) {
            val middleCents = (lowCents + highCents) / 2
            val middleAmount = middleCents.toMoney()
            if (wouldBeWithinTolerance(context, effectiveTargets, middleAmount)) {
                highCents = middleCents
            } else {
                lowCents = middleCents
            }
        }

        return highCents.toMoney()
    }

    private fun wouldBeWithinTolerance(
        context: AllocationContext,
        effectiveTargets: EffectiveTargets,
        contributionAmountPln: BigDecimal
    ): Boolean {
        val contributionByAssetClass = buildContributionPlan(
            currentValues = context.currentValues,
            targetsByAssetClass = effectiveTargets.targetsByAssetClass,
            totalCurrentValue = context.totalCurrentValue,
            contributionAmountPln = contributionAmountPln
        )
        return projectedSummary(
            context = context,
            effectiveTargets = effectiveTargets,
            contributionAmountPln = contributionAmountPln,
            contributionByAssetClass = contributionByAssetClass
        ).breachedBucketCount == 0
    }

    private fun scenarioAmounts(
        requestedAmountPln: BigDecimal,
        minimalContributionToTolerancePln: BigDecimal?
    ): List<BigDecimal> {
        val step = scenarioStep(requestedAmountPln)
        val candidates = linkedSetOf<BigDecimal>()
        val minimal = minimalContributionToTolerancePln?.takeIf { it > BigDecimal.ZERO }

        if (minimal != null && requestedAmountPln < minimal) {
            candidates += requestedAmountPln
            candidates += midpoint(requestedAmountPln, minimal).roundUpTo(step)
            candidates += minimal
            candidates += minimal.multiply(BigDecimal("1.25")).roundUpTo(step)
        } else {
            candidates += requestedAmountPln.divide(BigDecimal("2"), 2, RoundingMode.HALF_UP).roundUpTo(step)
            minimal?.let { candidates += it }
            candidates += requestedAmountPln
            candidates += requestedAmountPln.multiply(BigDecimal("1.50")).roundUpTo(step)
        }

        return candidates
            .filter { it > BigDecimal.ZERO }
            .map { it.money() }
            .distinct()
            .sorted()
    }

    private fun scenarioStep(requestedAmountPln: BigDecimal): BigDecimal = when {
        requestedAmountPln < BigDecimal("5000.00") -> BigDecimal("250.00")
        requestedAmountPln < BigDecimal("20000.00") -> BigDecimal("500.00")
        requestedAmountPln < BigDecimal("50000.00") -> BigDecimal("1000.00")
        else -> BigDecimal("2500.00")
    }

    private fun midpoint(first: BigDecimal, second: BigDecimal): BigDecimal =
        first.add(second).divide(BigDecimal("2"), 2, RoundingMode.HALF_UP)

    private fun <K> distributeAmount(amountPln: BigDecimal, weights: Map<K, BigDecimal>): Map<K, BigDecimal> {
        val normalizedAmount = amountPln.money()
        if (normalizedAmount <= BigDecimal.ZERO) {
            return emptyMap()
        }
        val positiveWeights = weights.entries.filter { it.value > BigDecimal.ZERO }
        if (positiveWeights.isEmpty()) {
            return emptyMap()
        }
        val totalWeight = positiveWeights.fold(BigDecimal.ZERO) { total, entry -> total.add(entry.value) }
        val provisionalShares = positiveWeights.mapIndexed { index, entry ->
            val rawShare = normalizedAmount
                .multiply(entry.value)
                .divide(totalWeight, 8, RoundingMode.HALF_UP)
            DistributedAmount(
                key = entry.key,
                floorAmount = rawShare.setScale(2, RoundingMode.DOWN),
                fractionalRemainder = rawShare.subtract(rawShare.setScale(2, RoundingMode.DOWN)),
                order = index
            )
        }
        val allocatedFloor = provisionalShares.fold(BigDecimal.ZERO) { total, share -> total.add(share.floorAmount) }
        val centsToDistribute = normalizedAmount
            .subtract(allocatedFloor)
            .movePointRight(2)
            .setScale(0, RoundingMode.UNNECESSARY)
            .toInt()
        val keysReceivingExtraCent = provisionalShares
            .sortedWith(
                compareByDescending<DistributedAmount<K>> { it.fractionalRemainder }
                    .thenBy { it.order }
            )
            .take(centsToDistribute)
            .map { it.key }
            .toSet()

        return provisionalShares.associate { share ->
            val extra = if (keysReceivingExtraCent.contains(share.key)) CENT else BigDecimal.ZERO
            share.key to share.floorAmount.add(extra).money()
        }
    }

    private fun suggestedContribution(
        gapValue: BigDecimal?,
        positiveGapSum: BigDecimal,
        availableCash: BigDecimal
    ): BigDecimal = when {
        gapValue == null || gapValue <= BigDecimal.ZERO -> BigDecimal.ZERO.money()
        positiveGapSum.signum() == 0 || availableCash.signum() == 0 -> BigDecimal.ZERO.money()
        availableCash >= positiveGapSum -> gapValue.money()
        else -> availableCash
            .multiply(gapValue)
            .divide(positiveGapSum, 8, RoundingMode.HALF_UP)
            .money()
    }

    private fun BigDecimal.scalePercent(): BigDecimal = setScale(2, RoundingMode.HALF_UP)
    private fun BigDecimal.money(): BigDecimal = setScale(2, RoundingMode.HALF_UP)
    private fun BigDecimal.toCents(): Long = movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).toLong()
    private fun Long.toMoney(): BigDecimal = BigDecimal(this).movePointLeft(2).money()
    private fun BigDecimal.roundUpTo(step: BigDecimal): BigDecimal =
        divide(step, 0, RoundingMode.CEILING).multiply(step).money()

    companion object {
        private val HUNDRED = BigDecimal("100")
        private val CENT = BigDecimal("0.01")
        private val DEPLOY_CASH_THRESHOLD_RATIO = BigDecimal("0.005")
        private val ASSET_CLASSES = listOf(AssetClass.EQUITIES, AssetClass.BONDS, AssetClass.CASH)
    }
}

private data class AllocationContext(
    val overview: PortfolioOverview,
    val targets: List<PortfolioTarget>,
    val targetsByAssetClass: Map<AssetClass, PortfolioTarget>,
    val settings: PortfolioRebalancingSettings,
    val currentValues: Map<AssetClass, BigDecimal>,
    val totalCurrentValue: BigDecimal
)

private data class EffectiveTargets(
    val targets: List<PortfolioTarget>,
    val targetsByAssetClass: Map<AssetClass, PortfolioTarget>
)

private data class DistributedAmount<K>(
    val key: K,
    val floorAmount: BigDecimal,
    val fractionalRemainder: BigDecimal,
    val order: Int
)

private data class SummaryInputs(
    val asOf: java.time.LocalDate,
    val valuationState: ValuationState,
    val currentValues: Map<AssetClass, BigDecimal>,
    val totalCurrentValue: BigDecimal,
    val targets: List<PortfolioTarget>,
    val targetsByAssetClass: Map<AssetClass, PortfolioTarget>,
    val toleranceBandPctPoints: BigDecimal,
    val rebalancingMode: RebalancingMode,
    val availableCash: BigDecimal
)

private data class SummaryMetrics(
    val positiveGapSum: BigDecimal,
    val negativeGapSum: BigDecimal,
    val breachedBucketCount: Int,
    val largestBandBreachPctPoints: BigDecimal?,
    val contributionTarget: AllocationBucketInput?
)

private fun AllocationBucketInput.toSummaryBucket(
    positiveGapSum: BigDecimal,
    availableCash: BigDecimal
): PortfolioAllocationBucket = PortfolioAllocationBucket(
    assetClass = assetClass,
    currentValuePln = currentValuePln,
    currentWeightPct = currentWeightPct,
    targetWeightPct = targetWeightPct,
    targetValuePln = targetValuePln,
    driftPctPoints = driftPctPoints,
    gapValuePln = gapValuePln,
    contributionToTargetPln = contributionToTargetPln,
    toleranceLowerPct = toleranceLowerPct,
    toleranceUpperPct = toleranceUpperPct,
    withinTolerance = withinTolerance,
    suggestedContributionPln = when {
        outsideToleranceGapValuePln <= BigDecimal.ZERO -> BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
        positiveGapSum.signum() == 0 || availableCash.signum() == 0 -> BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
        availableCash >= positiveGapSum -> outsideToleranceGapValuePln.setScale(2, RoundingMode.HALF_UP)
        else -> availableCash
            .multiply(outsideToleranceGapValuePln)
            .divide(positiveGapSum, 8, RoundingMode.HALF_UP)
            .setScale(2, RoundingMode.HALF_UP)
    },
    rebalanceAction = rebalanceAction,
    status = when {
        targetWeightPct == null -> AllocationBucketStatus.UNCONFIGURED
        withinTolerance -> AllocationBucketStatus.ON_TARGET
        outsideToleranceGapValuePln > BigDecimal.ZERO -> AllocationBucketStatus.UNDERWEIGHT
        outsideToleranceGapValuePln < BigDecimal.ZERO -> AllocationBucketStatus.OVERWEIGHT
        else -> AllocationBucketStatus.ON_TARGET
    }
)

data class PortfolioAllocationSummary(
    val asOf: java.time.LocalDate,
    val valuationState: ValuationState,
    val configured: Boolean,
    val toleranceBandPctPoints: BigDecimal,
    val rebalancingMode: RebalancingMode,
    val targetWeightSumPct: BigDecimal,
    val totalCurrentValuePln: BigDecimal,
    val availableCashPln: BigDecimal,
    val breachedBucketCount: Int,
    val largestBandBreachPctPoints: BigDecimal?,
    val recommendedAction: PortfolioAllocationAction,
    val recommendedAssetClass: AssetClass?,
    val recommendedContributionPln: BigDecimal,
    val remainingContributionGapPln: BigDecimal,
    val fullRebalanceBuyAmountPln: BigDecimal,
    val fullRebalanceSellAmountPln: BigDecimal,
    val requiresSelling: Boolean,
    val buckets: List<PortfolioAllocationBucket>
)

data class PortfolioContributionPlan(
    val amountPln: BigDecimal,
    val targetMix: PortfolioContributionPlanTargetMix,
    val projected: PortfolioAllocationSummary,
    val minimalContributionToTolerancePln: BigDecimal?,
    val scenarios: List<PortfolioContributionPlanScenario>,
    val buckets: List<PortfolioContributionPlanBucket>
)

data class PortfolioManualContributionPreview(
    val amountPln: BigDecimal,
    val projected: PortfolioAllocationSummary,
    val buckets: List<PortfolioContributionPlanBucket>
)

data class PortfolioContributionPlanTargetMix(
    val equitiesTargetWeightPct: BigDecimal?,
    val bondsTargetWeightPct: BigDecimal?,
    val cashTargetWeightPct: BigDecimal?,
    val overridden: Boolean
)

data class PortfolioContributionPlanScenario(
    val amountPln: BigDecimal,
    val withinTolerance: Boolean,
    val breachedBucketCount: Int,
    val remainingContributionGapPln: BigDecimal,
    val projectedAction: PortfolioAllocationAction,
    val buckets: List<PortfolioContributionPlanScenarioBucket>
)

data class PortfolioContributionPlanScenarioBucket(
    val assetClass: AssetClass,
    val plannedContributionPln: BigDecimal,
    val projectedWeightPct: BigDecimal,
    val projectedDriftPctPoints: BigDecimal?,
    val projectedStatus: AllocationBucketStatus
)

data class PortfolioContributionPlanBucket(
    val assetClass: AssetClass,
    val plannedContributionPln: BigDecimal,
    val projectedValuePln: BigDecimal,
    val projectedWeightPct: BigDecimal,
    val projectedDriftPctPoints: BigDecimal?,
    val projectedGapValuePln: BigDecimal?,
    val projectedStatus: AllocationBucketStatus
)

data class PortfolioAllocationBucket(
    val assetClass: AssetClass,
    val currentValuePln: BigDecimal,
    val currentWeightPct: BigDecimal,
    val targetWeightPct: BigDecimal?,
    val targetValuePln: BigDecimal?,
    val driftPctPoints: BigDecimal?,
    val gapValuePln: BigDecimal?,
    val contributionToTargetPln: BigDecimal?,
    val toleranceLowerPct: BigDecimal?,
    val toleranceUpperPct: BigDecimal?,
    val withinTolerance: Boolean,
    val suggestedContributionPln: BigDecimal,
    val rebalanceAction: AllocationBucketAction,
    val status: AllocationBucketStatus
)

data class AllocationBucketInput(
    val assetClass: AssetClass,
    val currentValuePln: BigDecimal,
    val currentWeightPct: BigDecimal,
    val targetWeightPct: BigDecimal?,
    val targetValuePln: BigDecimal?,
    val driftPctPoints: BigDecimal?,
    val gapValuePln: BigDecimal?,
    val contributionToTargetPln: BigDecimal?,
    val toleranceLowerPct: BigDecimal?,
    val toleranceUpperPct: BigDecimal?,
    val withinTolerance: Boolean,
    val outsideToleranceGapValuePln: BigDecimal,
    val rebalanceAction: AllocationBucketAction
)

enum class AllocationBucketStatus {
    UNDERWEIGHT,
    OVERWEIGHT,
    ON_TARGET,
    UNCONFIGURED
}

enum class AllocationBucketAction {
    BUY,
    SELL,
    HOLD,
    UNCONFIGURED
}

enum class PortfolioAllocationAction {
    UNCONFIGURED,
    WITHIN_TOLERANCE,
    DEPLOY_EXISTING_CASH,
    WAIT_FOR_NEXT_CONTRIBUTION,
    FULL_REBALANCE
}
