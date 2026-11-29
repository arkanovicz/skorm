package com.republicate.skorm.jdbc;

/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */


import com.republicate.skorm.GeneratedKeyMarker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Closeable;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * this class encapsulates a jdbc PreparedStatement (and a potential ResultSet encapsulated by its base class).
 *
 *  @author <a href=mailto:claude.brisson@gmail.com>Claude Brisson</a>
 *
 */
public class PooledStatement implements Closeable // TODO implements RowValues
{
    protected static Logger logger = LoggerFactory.getLogger("jdbc");

    /**
     * time tag.
     */
    private long tagTime = 0;

    /**
     * valid statement?
     */
    private boolean valid = true;

    /**
     * is this object in use? Set under the pool's lock, cleared by its holder alone, on any thread.
     */
    private volatile boolean inUse = false;

    /**
     * database connection.
     */
    protected Connection connection = null;

    /**
     * wrapped prepared statement.
     */
    private transient PreparedStatement preparedStatement = null;

    /**
     * result set.
     */
    protected transient ResultSet resultSet = null;

    /**
     * build a new PooledStatement.
     *
     * @param connection database connection
     * @param preparedStatement wrapped prepared statement
     */
    public PooledStatement(Connection connection, PreparedStatement preparedStatement)
    {
        this.connection = connection;
        this.preparedStatement = preparedStatement;
    }

    /**
     * get the time tag of this pooled object.
     *
     * @return the time tag
     */
    public long getTagTime()
    {
        return tagTime;
    }

    /**
     * reset the time tag.
     */
    public void resetTagTime()
    {
        tagTime = System.currentTimeMillis();
    }

    /**
     * notify this object that it is in use.
     */
    public void notifyInUse()
    {
        inUse = true;
        resetTagTime();
    }

    /**
     * notify this object that it is no more in use.
     */
    public void notifyOver()
    {
        try
        {
            if(resultSet != null && !resultSet.isClosed())
            {
                resultSet.close();
            }
        }
        catch(SQLException sqle) {}    // ignore
        resultSet = null;
        inUse = false;
    }

    /**
     * check whether this pooled object is marked as valid or invalid.
     * (used in the recovery execute)
     *
     * @return whether this object is in use
     */
    public boolean isValid()
    {
        try
        {
            // some drivers (DuckDB's) close a statement when its execution fails
            return preparedStatement != null && valid && !preparedStatement.isClosed();
        }
        catch (SQLException sqle)
        {
            return false;
        }
    }

    /** rows the driver fetches at a time, where it honours it (PostgreSQL: forward-only, autocommit off) */
    public synchronized void setFetchSize(int rows) throws SQLException
    {
        preparedStatement.setFetchSize(rows);
    }

    public synchronized ResultSet executeQuery(Object... paramValues) throws SQLException
    {
        getConnection().enterBusyState();
        try
        {
            setParamValues(paramValues);
            return resultSet = preparedStatement.executeQuery();
        }
        finally
        {
            getConnection().leaveBusyState();
        }
    }

    public synchronized long executeUpdate(Object... paramValues) throws SQLException
    {
        getConnection().enterBusyState();
        try
        {
            long count = 0;
            setParamValues(paramValues);
            if (!preparedStatement.execute())
            {
                count = preparedStatement.getUpdateCount();
            }
            return count;
        }
        finally
        {
            getConnection().leaveBusyState();
        }
    }


    private void setParamValues(Object[] paramValues) throws SQLException
    {
        if (logger.isTraceEnabled())
        {
            logger.trace("params-{}", Arrays.asList(paramValues));
        }
        Vendor vendor = connection == null ? null : connection.getVendor();
        boolean pedanticCasts = vendor != null && vendor.hasPedanticCasts();
        for (int i = 0; i < paramValues.length; ++i)
        {
            Object value = paramValues[i];
            if (value instanceof GeneratedKeyMarker) break;
            Object written = ClassMapper.write(value);
            if (ClassMapper.isArray(written))
            {
                // a List binds as a SQL array (WHERE col = ANY(?)); on a pedantic vendor the literal goes untyped
                // like a string, so the column types it: an enum column, or an empty list, need no cast in the SQL
                if (vendor == null || !vendor.hasArrays())
                {
                    throw new SQLException("vendor " + (vendor == null ? "unknown" : vendor.getTag()) + " has no SQL arrays: cannot bind " + written.getClass().getSimpleName());
                }
                Object[] elements = ClassMapper.elements(written);
                if (pedanticCasts)
                {
                    preparedStatement.setObject(i + 1, ClassMapper.arrayLiteral(elements), Types.OTHER);
                }
                else
                {
                    preparedStatement.setArray(i + 1, connection.createArrayOf(ClassMapper.arrayTypeName(elements), elements));
                }
            }
            // Pedantic vendors (PostgreSQL) won't apply an implicit varchar->enum cast in operator
            // contexts (WHERE enum = ?); binding strings untyped lets the server infer the type.
            else if (pedanticCasts && written instanceof String)
            {
                preparedStatement.setObject(i + 1, written, Types.OTHER);
            }
            else
            {
                preparedStatement.setObject(i + 1, written);
            }
        }
    }

    /**
     * issue the modification query of this prepared statement.
     *
     * @param params parameter values
     * @exception SQLException thrown by the database engine
     * @return the numer of affected rows
     */
    public synchronized int update(List params) throws SQLException
    {
        connection.enterBusyState();
        try
        {
            Object arrParams[] = new Object[params.size()];
            setParamValues((Object[])params.toArray(arrParams));

            int rows = preparedStatement.executeUpdate();

            return rows;
        }
        finally
        {
            connection.leaveBusyState();
            notifyOver();
        }
    }

    /**
     * get the object value of the specified resultset column.
     *
     * @param key the name of the resultset column
     * @exception SQLException thrown by the database engine
     * @return the object value returned by jdbc
     */
    // TODO
//    public synchronized Serializable get(Object key) throws SQLException
//    {
//        if(!(key instanceof String) || resultSet == null)
//        {
//            return null;
//        }
//
//        Serializable ret = (Serializable)resultSet.getObject((String)key);
//
//        return ret;
//    }
//
//    public Set<String> keySet() throws SQLException
//    {
//        if(resultSet == null) return new HashSet<String>();
//        return new HashSet<String>(SqlUtils.getColumnNames(resultSet));
//    }

    /**
     * get the last insert id.
     *
     * @exception SQLException thrown by the database engine
     * @return the last insert id
     */
    public synchronized long getLastInsertID(String keyColumn) throws SQLException
    {
        return connection.getLastInsertId(preparedStatement, keyColumn);
    }

    /**
     * close this statement.
     */
    @Override
    public synchronized void close()
    {
        if(preparedStatement != null)
        {
            try {
                preparedStatement.close();
            }
            catch (SQLException sqle) {
                // ignore bug log
                logger.warn("error while closing prepared statement", sqle);
            }
        }
    }

    /**
     * get statement Connection.
     *
     *  @return the Connection object (usually a ConnectionWrapper object)
     */
    public Connection getConnection()
    {
        return connection;
    }

    /**
     * check whether this pooled object is in use.
     *
     * @return whether this object is in use
     */
    public boolean isInUse()
    {
        return inUse;
    }

    /**
     * definitely mark this statement as meant to be deleted.
     */
    public void setInvalid()
    {
        valid = false;
    }
}
