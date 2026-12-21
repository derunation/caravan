package com.example.caravan.network;

import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.views.IBuildingView;
import com.minecolonies.core.network.messages.server.AbstractBuildingServerMessage;

/**
 * Base class for the mod's client -> server building messages on Forge 1.20.1.
 */
public abstract class CaravanBuildingServerMessage<T extends IBuilding> extends AbstractBuildingServerMessage<T>
{
    protected CaravanBuildingServerMessage()
    {
        super();
    }

    protected CaravanBuildingServerMessage(final IBuildingView buildingView)
    {
        super(buildingView);
    }

    /** Send this message to the server using the mod's own Forge channel. */
    public void sendToServer()
    {
        CaravanNetwork.sendToServer(this);
    }
}
