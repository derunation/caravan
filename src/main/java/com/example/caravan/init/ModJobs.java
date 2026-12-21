package com.example.caravan.init;

import com.example.caravan.CaravanMod;
import com.example.caravan.colony.jobs.JobCaravanLeader;
import com.example.caravan.colony.jobs.JobCaravanMember;
import com.minecolonies.api.colony.jobs.registry.JobEntry;
import com.minecolonies.core.colony.jobs.views.DefaultJobView;
import net.minecraft.resources.ResourceLocation;

/**
 * 创建商队领袖/商队成员职业条目，并注册到 minecolonies 的 JOBS 注册表
 * （1.20.1 使用 MineColonies 暴露的 DeferredRegister）。
 */
public final class ModJobs
{
    private ModJobs()
    {
    }

    public static void registerJobs()
    {
        final JobEntry leader = new JobEntry.Builder()
            .setJobProducer(JobCaravanLeader::new)
            .setJobViewProducer(() -> DefaultJobView::new)
            .setRegistryName(new ResourceLocation(CaravanMod.MODID, "caravan_leader"))
            .createJobEntry();
        final JobEntry member = new JobEntry.Builder()
            .setJobProducer(JobCaravanMember::new)
            .setJobViewProducer(() -> DefaultJobView::new)
            .setRegistryName(new ResourceLocation(CaravanMod.MODID, "caravan_member"))
            .createJobEntry();
        CaravanMod.JOB_CARAVAN_LEADER = leader;
        CaravanMod.JOB_CARAVAN_MEMBER = member;
        CaravanMod.JOBS.register("caravan_leader", () -> leader);
        CaravanMod.JOBS.register("caravan_member", () -> member);
    }
}
